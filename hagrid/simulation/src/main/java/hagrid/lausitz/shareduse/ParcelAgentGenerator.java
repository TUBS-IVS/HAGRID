package hagrid.lausitz.shareduse;

import hagrid.lausitz.DeliveryDistrictBuilder;
import hagrid.core.util.Delivery;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.*;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;

import java.util.List;
import java.util.Random;

/**
 * Turns POOLED delivery-district stops (see {@link DeliveryDistrictBuilder}) into dummy
 * parcel-persons: plan = act(parcelDepot @ the district's depot, endTime = jittered submit
 * time) -> leg(drt) -> act(parcelDelivery @ the pooled stop's link). The drt departure triggers
 * the native request submission (spike Sec 2, path b).
 *
 * <p>Provider identity is dissolved both operationally (Einheitsunternehmen) AND structurally
 * as of spec 2026-08-17 (D2/D7/D8/D9): every provider's parcels at the same segment are already
 * pooled into ONE {@link DeliveryDistrictBuilder.PooledStop} upstream, and that stop originates
 * at its DISTRICT's depot, not at any one provider's own depot. The old M4(b) provider-tagged
 * depot assignment (and its nearest-depot fallback for an untagged provider) is gone —
 * {@code DeliveryDistrictBuilder} already assigned every stop to its nearest OPEN depot before
 * this class ever sees it, and 1c always calls it with {@code maxJobsPerDistrict =
 * Integer.MAX_VALUE} (D8 — 1c has no jsprit, so a catchment split would only rename persons).</p>
 */
public final class ParcelAgentGenerator {

    private static final Logger LOG = LogManager.getLogger(ParcelAgentGenerator.class);
    private static final GeometryFactory GF = new GeometryFactory();

    /**
     * @param personsAdded          parcel-persons written into the population
     * @param parcels               parcels carried by those persons (the injected demand)
     * @param skippedSameLink       stops dropped because their delivery link IS their depot link
     * @param clippedOutside        stops dropped because they fall outside the service area
     * @param skippedSameLinkParcels parcels on the yard-gate stops. A model artefact
     *        ({@code DefaultPassengerRequestValidator} rejects {@code from == to}), NOT a delivery
     *        failure -- and unreconstructable downstream, because no agent, plan or event ever
     *        mentions these parcels. Reported so the KPI layer can state the delivery rate on the
     *        demand base the Baseline uses instead of the injected base (spec 2026-08-25 section 3).
     * @param clippedOutsideParcels parcels on the out-of-area stops. Kept apart from the yard-gate
     *        count on purpose: this one is a demand-definition loss, the other a model artefact.
     */
    public record Result(int personsAdded, int parcels, int skippedSameLink, int clippedOutside,
                         int skippedSameLinkParcels, int clippedOutsideParcels,
                         int shiftedFromDepotLink, int shiftedFromDepotLinkParcels, boolean doorAccess) {

        public Result(int personsAdded, int parcels, int skippedSameLink, int clippedOutside,
                      int skippedSameLinkParcels, int clippedOutsideParcels) {
            this(personsAdded, parcels, skippedSameLink, clippedOutside, skippedSameLinkParcels,
                    clippedOutsideParcels, 0, 0, false);
        }

        /** Every parcel offered to {@code generate}: injected plus both loss channels. */
        public int parcelsOffered() {
            return parcels + skippedSameLinkParcels + clippedOutsideParcels;
        }
    }

    private ParcelAgentGenerator() {
    }

    /** M4(c): a pooled stop resolves to ONE channel. If ANY part is B2B, resolve from that B2B
     *  part so its mandatory door delivery is not silently overridden by an earlier B2C part;
     *  otherwise resolve from the first part. Currently inert under Phase 1's empty locker list
     *  (every resolution returns DOOR regardless of parcel type) - this is a safeguard for
     *  Phase 2, once real locker locations make the channel choice matter. */
    static Delivery channelRepresentative(List<Delivery> parts) {
        for (Delivery part : parts) {
            if (part.getParcelType() == Delivery.ParcelType.B2B) {
                return part;
            }
        }
        return parts.get(0);
    }

    /**
     * M2 (segment-split): split a pooled stop's total parcel amount into sub-loads of at most
     * {@link SharedUse#PARCEL_SLOTS} each, spread EVENLY over the fewest chunks that fit,
     * e.g. 45 -&gt; [15,15,15].
     *
     * <p><b>Why even and not full-slots-first (2026-08-27).</b> The earlier version filled full
     * slots first, so 45 became [20,20,5]. A segment of exactly PARCEL_SLOTS fits only a vehicle
     * whose whole parcel dimension is free, and that is not a theoretical concern: in the
     * {@code d1c_dep7_f140_chi600} run, of 52 size-20 legs <b>0 %</b> ever boarded a vehicle that
     * already carried a parcel, against 33–67 % for sizes below 10. Those segments consequently
     * queued a median <b>10.2 h</b> for a parcel-empty vehicle and <b>22.4 %</b> of them ran past
     * the 21:00 delivery window, while every size below 10 lost nothing at all — 335 undelivered
     * parcels, all of them from the largest segments. Filling full slots first maximises the
     * number of such segments (67 of 945); the even split leaves 5, and it is the operationally
     * realistic choice anyway, since no depot loads 20+20+5 when 15+15+15 is available.
     *
     * <p>The chunk COUNT is deliberately identical to the old split ({@code ceil(amount/SLOTS)}),
     * so the reshape adds no requests and no door visits. It is not quite free: evening out a
     * small remainder chunk raises the door dwell, because {@code segmentDwellSeconds} saturates
     * at 8 parcels — measured on the dep7 demand, +4.0 vehicle-hours in total, against a
     * 1066 vehicle-hour idle pool. Depot loading is unchanged (linear below its own cap).
     *
     * <p>Chunks differ by at most one parcel. A chunk can still equal PARCEL_SLOTS when the
     * amount is an exact multiple of it (20 -&gt; [20], 40 -&gt; [20,20]); moving those off the
     * boundary would need an extra chunk, i.e. an extra door visit, and is deliberately not done
     * here.
     *
     * <p>Package-private so a test can assert the arithmetic directly, without routing it
     * through a full population build (same reason as
     * {@code ChiGateInsertionCostCalculator#detourOnlySeconds}).
     */
    static List<Integer> splitLoad(int amount) {
        return splitLoad(amount, SharedUse.PARCEL_SLOTS);
    }

    /**
     * As {@link #splitLoad(int)} with a sub-load limit of {@code cap} parcels instead of
     * {@link SharedUse#PARCEL_SLOTS} (probe {@link Probe#SEGMENT_CAP_PROPERTY}). A smaller cap adds
     * requests and door visits; the door dwell saturates at 8 parcels
     * ({@link SharedUse#segmentDwellSeconds}), so splitting a stop above that size also adds dwell.
     */
    static List<Integer> splitLoad(int amount, int cap) {
        if (cap < 1 || cap > SharedUse.PARCEL_SLOTS) {
            throw new IllegalArgumentException("segment cap must be in 1.." + SharedUse.PARCEL_SLOTS + ": " + cap);
        }
        List<Integer> subLoads = new java.util.ArrayList<>();
        if (amount <= 0) {
            return subLoads;
        }
        int chunks = (amount + cap - 1) / cap;
        int base = amount / chunks;
        int remainder = amount % chunks;
        for (int i = 0; i < chunks; i++) {
            subLoads.add(base + (i < remainder ? 1 : 0));
        }
        return subLoads;
    }

    /** As {@link #generate(List, Geometry, Network, Population, long, boolean)} without door access ({@code drtStops=door}). */
    public static Result generate(List<DeliveryDistrictBuilder.District> districts,
                                  Geometry serviceArea, Network drtNetwork,
                                  Population population, long seed) {
        return generate(districts, serviceArea, drtNetwork, population, seed, false);
    }

    /**
     * @param doorAccess {@code drtStops=virtual} (spec 2026-11-17 section 4.7): the router then uses exactly
     *                   the depot and door links written here, so (B7 fix round 1) both are snapped by
     *                   their drop-off point ({@link ParcelLinkSnap}: shortest in-link of the nearest
     *                   eligible to-node) instead of by the nearest link, and the yard-gate guard checks
     *                   the pair the router uses. A stop whose door link IS the depot link is shifted to
     *                   {@link #shiftedDoorLink} (counted in {@link Result#shiftedFromDepotLink()}) instead
     *                   of being dropped; only when no neighbour link's to-node lies within
     *                   {@code DrtStops.DOOR_SHIFT_MAX_M} of the address is it dropped, with an error naming
     *                   person and links. The submit times of the stops the door arm keeps are the door
     *                   arm's (same draws of {@code seed}); a stop only door access keeps draws from its
     *                   own stream ({@link #ownStream}). {@code false} = the behaviour before the key
     *                   (nearest-link snap, drop every yard-gate stop; the native finder ignored these
     *                   links anyway).
     */
    public static Result generate(List<DeliveryDistrictBuilder.District> districts,
                                  Geometry serviceArea, Network drtNetwork,
                                  Population population, long seed, boolean doorAccess) {
        return generate(districts, serviceArea, drtNetwork, population, seed, doorAccess,
                Probe.fromSystemProperties());
    }

    /**
     * Short-test switches (BACKLOG 2026-11-26, "Reihenfolge der Paketanfragen"), read from system
     * properties of the PREPARE step. They are NOT runner keys: neither the inputs fingerprint nor
     * run_metadata.json records them, so every probe arm needs its own {@code tag}.
     *
     * @param submitOrder {@code random} (default): submit time uniform in the submit window per
     *                    sub-load, as before. {@code sweep}: per district the sub-loads are ordered
     *                    by the angle of their stop around the depot and spread evenly over the same
     *                    window - the marginal distribution of submit times stays uniform, only
     *                    which stop gets which time changes.
     * @param segmentCap  largest sub-load in parcels, 1..{@link SharedUse#PARCEL_SLOTS} (default)
     */
    public record Probe(String submitOrder, int segmentCap) {
        public static final String SUBMIT_ORDER_PROPERTY = "hagrid.probe.parcelSubmitOrder";
        public static final String SEGMENT_CAP_PROPERTY = "hagrid.probe.parcelSegmentCap";
        public static final String RANDOM = "random";
        public static final String SWEEP = "sweep";
        public static final Probe OFF = new Probe(RANDOM, SharedUse.PARCEL_SLOTS);

        public Probe {
            if (!RANDOM.equals(submitOrder) && !SWEEP.equals(submitOrder)) {
                throw new IllegalArgumentException("Invalid " + SUBMIT_ORDER_PROPERTY + ": '" + submitOrder
                        + "' (allowed: " + RANDOM + ", " + SWEEP + ")");
            }
            if (segmentCap < 1 || segmentCap > SharedUse.PARCEL_SLOTS) {
                throw new IllegalArgumentException("Invalid " + SEGMENT_CAP_PROPERTY + ": " + segmentCap
                        + " (allowed: 1.." + SharedUse.PARCEL_SLOTS + ")");
            }
        }

        public boolean isOff() {
            return equals(OFF);
        }

        public static Probe fromSystemProperties() {
            String order = System.getProperty(SUBMIT_ORDER_PROPERTY, RANDOM).trim().toLowerCase(java.util.Locale.ROOT);
            String cap = System.getProperty(SEGMENT_CAP_PROPERTY);
            return new Probe(order, cap == null ? SharedUse.PARCEL_SLOTS : Integer.parseInt(cap.trim()));
        }
    }

    /** A written sub-load, kept only under {@code sweep} to re-time it after the loop. */
    record Written(String district, org.matsim.api.core.v01.Coord depot,
                   org.matsim.api.core.v01.Coord stop, int index, int part, Activity depotActivity) {
        double angle() {
            return Math.atan2(stop.getY() - depot.getY(), stop.getX() - depot.getX());
        }
    }

    /**
     * {@code sweep}: per district, order by angle around the depot (ties: stop index, then part) and
     * set submit time {@code FROM + (rank + 0.5) / n * (TO - FROM)}. Deterministic, no random draw.
     */
    static void retimeBySweep(List<Written> written) {
        java.util.Map<String, List<Written>> byDistrict = new java.util.LinkedHashMap<>();
        for (Written w : written) {
            byDistrict.computeIfAbsent(w.district(), k -> new java.util.ArrayList<>()).add(w);
        }
        for (List<Written> group : byDistrict.values()) {
            group.sort(java.util.Comparator.comparingDouble(Written::angle)
                    .thenComparingInt(Written::index).thenComparingInt(Written::part));
            int n = group.size();
            for (int rank = 0; rank < n; rank++) {
                group.get(rank).depotActivity().setEndTime(SharedUse.SUBMIT_FROM_S
                        + (rank + 0.5) / n * (SharedUse.SUBMIT_TO_S - SharedUse.SUBMIT_FROM_S));
            }
        }
    }

    /** As the six-argument {@code generate}, with the short-test switches given explicitly. */
    public static Result generate(List<DeliveryDistrictBuilder.District> districts,
                                  Geometry serviceArea, Network drtNetwork,
                                  Population population, long seed, boolean doorAccess, Probe probe) {
        if (!probe.isOff()) {
            LOG.warn("PROBE ACTIVE (not a runner key, not in fingerprint or run_metadata): {}={}, {}={}",
                    Probe.SUBMIT_ORDER_PROPERTY, probe.submitOrder(), Probe.SEGMENT_CAP_PROPERTY,
                    probe.segmentCap());
        }
        List<Written> written = new java.util.ArrayList<>();
        DeliveryChannelResolver resolver = new DeliveryChannelResolver(List.of(), 500.0); // Phase 1: no lockers
        Random rnd = new Random(seed);
        PopulationFactory pf = population.getFactory();
        hagrid.lausitz.drt.stops.ParcelLinkSnap snap = doorAccess
                ? new hagrid.lausitz.drt.stops.ParcelLinkSnap(drtNetwork, serviceArea) : null;

        int persons = 0, parcels = 0, skipped = 0, outside = 0, index = 0;
        int skippedParcels = 0, outsideParcels = 0, shifted = 0, shiftedParcels = 0;
        for (DeliveryDistrictBuilder.District district : districts) {
            // the door arm's snap: also under door access, to keep the door arm's submit-time draws (M2)
            Link nearestDepotLink = NetworkUtils.getNearestLinkExactly(drtNetwork, district.depot().coord());
            Link depotLink = doorAccess ? snap.snap(district.depot().coord()) : nearestDepotLink;
            for (DeliveryDistrictBuilder.PooledStop stop : district.stops()) {
                index++;                     // DBF has no id column, and a pooled stop doesn't
                                              // get one either -> index is the identity
                if (!serviceArea.contains(GF.createPoint(new org.locationtech.jts.geom.Coordinate(
                        stop.coord().getX(), stop.coord().getY())))) {
                    outside++;
                    outsideParcels += stop.totalParcels();
                    continue;
                }
                Link nearestSegmentLink = NetworkUtils.getNearestLinkExactly(drtNetwork, stop.coord());
                // whether the door arm keeps this stop and so draws its submit times from rnd
                boolean doorArmKeeps = !nearestDepotLink.getId().equals(nearestSegmentLink.getId());
                Link segmentLink = doorAccess ? snap.snap(stop.coord()) : nearestSegmentLink;
                if (depotLink.getId().equals(segmentLink.getId()) && doorAccess) {
                    String person = SharedUse.PARCEL_PERSON_PREFIX + district.id() + "_" + index;
                    java.util.Optional<Link> shift = shiftedDoorLink(drtNetwork, depotLink, stop.coord());
                    if (shift.isPresent()) {
                        shifted++;
                        shiftedParcels += stop.totalParcels();
                        LOG.info("parcel stop {} ({}): door link {} is the depot link - shifted to {} (drop-off node"
                                        + " {} m from the address)", index, person, segmentLink.getId(), shift.get().getId(),
                                String.format(java.util.Locale.ROOT, "%.1f", toNodeDistance(shift.get(), stop.coord())));
                        segmentLink = shift.get();
                    } else {
                        LOG.error("parcel stop {} ({}): door link {} is the depot link and no routable neighbour link"
                                        + " drops off within {} m of the address {} - dropped ({} parcels)", index, person,
                                segmentLink.getId(), hagrid.lausitz.drt.stops.DrtStops.DOOR_SHIFT_MAX_M, stop.coord(),
                                stop.totalParcels());
                    }
                }
                List<Integer> subLoads = splitLoad(stop.totalParcels(), probe.segmentCap());
                if (depotLink.getId().equals(segmentLink.getId())) {
                    skipped++;                       // DefaultPassengerRequestValidator rejects from==to
                    skippedParcels += stop.totalParcels();
                    LOG.warn("parcel stop {} snaps to its depot link {} - skipped", index,
                            depotLink.getId());
                    if (doorAccess && doorArmKeeps) {
                        subLoads.forEach(s -> rnd.nextDouble());   // the door arm's draws for this stop (M2)
                    }
                    continue;
                }
                // door arm, and door access on the stops the door arm keeps: the shared stream; a stop only
                // door access keeps: its own stream, so it moves no later stop's draw (M2)
                Random draws = !doorAccess || doorArmKeeps ? rnd : ownStream(seed, index);

                // M2 (segment-split): a pooled stop can carry more parcels than a Shared-Use
                // vehicle has slots (PARCEL_SLOTS=20) - such a 2D load could never fit and would
                // be undeliverable-by-construction. Split into >=1 sub-loads of <=20 parcels
                // each, all visiting the same physical depot/stop point (dense point -> multiple
                // visits). (subLoads: split above.)
                // A pooled stop can mix channels; resolve from a B2B part when one is present
                // (channelRepresentative) so B2B's mandatory door delivery is not silently
                // overridden by an earlier B2C part - inert today under the Phase-1 (locker-free)
                // resolver, which returns DOOR regardless.
                String channel = resolver.resolve(channelRepresentative(stop.parts())).name();
                // One deadline for every parcel type, and the same one the Baseline and 1d use
                // (user decision 2026-07-30). See DeliveryDay.
                double windowEnd = SharedUse.WINDOW_END_S;

                for (int part = 0; part < subLoads.size(); part++) {
                    int subLoad = subLoads.get(part);
                    String idSuffix = subLoads.size() > 1 ? "_p" + part : "";
                    Person p = pf.createPerson(Id.createPersonId(SharedUse.PARCEL_PERSON_PREFIX
                            + district.id() + "_" + index + idSuffix));
                    PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
                    p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, subLoad);
                    p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE,
                            SharedUse.segmentDwellSeconds(subLoad));
                    p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE, channel);
                    p.getAttributes().putAttribute("district", district.id());
                    p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, windowEnd);

                    Plan plan = pf.createPlan();
                    Activity depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, depotLink.getId());
                    depot.setCoord(district.depot().coord());
                    depot.setEndTime(SharedUse.SUBMIT_FROM_S
                            + draws.nextDouble() * (SharedUse.SUBMIT_TO_S - SharedUse.SUBMIT_FROM_S));
                    plan.addActivity(depot);
                    plan.addLeg(pf.createLeg("drt"));
                    Activity delivery = pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY,
                            segmentLink.getId());
                    delivery.setCoord(stop.coord());
                    plan.addActivity(delivery);
                    p.addPlan(plan);
                    population.addPerson(p);
                    persons++;
                    parcels += subLoad;
                    if (Probe.SWEEP.equals(probe.submitOrder())) {
                        written.add(new Written(district.id(), district.depot().coord(), stop.coord(),
                                index, part, depot));
                    }
                }
            }
        }
        retimeBySweep(written);   // empty unless submitOrder=sweep
        LOG.info("ParcelAgentGenerator: {} parcel-persons ({} parcels), {} outside area "
                + "({} parcels), {} same-link skipped ({} parcels)",
                persons, parcels, outside, outsideParcels, skipped, skippedParcels);
        if (doorAccess) {
            LOG.info("ParcelAgentGenerator (door access): {} yard-gate stops shifted to a neighbour link ({} parcels)",
                    shifted, shiftedParcels);
        }
        return new Result(persons, parcels, skipped, outside, skippedParcels, outsideParcels,
                shifted, shiftedParcels, doorAccess);
    }

    /**
     * The yard-gate shift (spec 2026-11-17 section 4.7): among the links of {@code drtNetwork} that share a
     * node with {@code depotLink} (in- and out-links of both its nodes, the depot link excluded - all of them
     * routable, the DRT network is strongly connected after {@code MultimodalNetworkCleaner}), the one whose
     * drop-off point (its TO-NODE, where DVRP serves the request) is nearest to the address {@code address}
     * (ties: smallest link id), if that node lies within {@code DrtStops.DOOR_SHIFT_MAX_M} of it.
     * Deterministic.
     */
    static java.util.Optional<Link> shiftedDoorLink(Network drtNetwork, Link depotLink, org.matsim.api.core.v01.Coord address) {
        java.util.Set<Link> candidates = new java.util.LinkedHashSet<>();
        for (org.matsim.api.core.v01.network.Node n : List.of(depotLink.getFromNode(), depotLink.getToNode())) {
            candidates.addAll(n.getInLinks().values());
            candidates.addAll(n.getOutLinks().values());
        }
        candidates.removeIf(l -> l.getId().equals(depotLink.getId()) || !drtNetwork.getLinks().containsKey(l.getId()));
        return candidates.stream()
                .filter(l -> toNodeDistance(l, address) <= hagrid.lausitz.drt.stops.DrtStops.DOOR_SHIFT_MAX_M)
                .min(java.util.Comparator.comparingDouble((Link l) -> toNodeDistance(l, address))
                        .thenComparing(l -> l.getId().toString()));
    }

    /** Distance from {@code c} to the drop-off point of {@code l} (its to-node). */
    private static double toNodeDistance(Link l, org.matsim.api.core.v01.Coord c) {
        return org.matsim.core.utils.geometry.CoordUtils.calcEuclideanDistance(l.getToNode().getCoord(), c);
    }

    /**
     * Submit-time stream of a stop that only door access keeps (M2): seeded by {@code seed} and the stop
     * index, so it draws nothing from the shared stream and every stop the door arm keeps gets the door
     * arm's submit times.
     */
    static Random ownStream(long seed, int index) {
        return new Random(seed ^ (0x9E3779B97F4A7C15L * index));
    }
}
