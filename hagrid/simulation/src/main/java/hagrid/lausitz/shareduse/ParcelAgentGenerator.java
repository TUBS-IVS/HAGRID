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
        List<Integer> subLoads = new java.util.ArrayList<>();
        if (amount <= 0) {
            return subLoads;
        }
        int chunks = (amount + SharedUse.PARCEL_SLOTS - 1) / SharedUse.PARCEL_SLOTS;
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
     *                   the depot and door links written here, so the yard-gate guard checks the pair the
     *                   router uses. A stop whose door link IS the depot link is shifted to
     *                   {@link #shiftedDoorLink} (counted in {@link Result#shiftedFromDepotLink()}) instead
     *                   of being dropped; only when no neighbour link lies within
     *                   {@code DrtStops.DOOR_SHIFT_MAX_M} is it dropped, with an error naming person and
     *                   links. {@code false} = the behaviour before the key (drop every yard-gate stop; the
     *                   native finder ignored these links anyway).
     */
    public static Result generate(List<DeliveryDistrictBuilder.District> districts,
                                  Geometry serviceArea, Network drtNetwork,
                                  Population population, long seed, boolean doorAccess) {
        DeliveryChannelResolver resolver = new DeliveryChannelResolver(List.of(), 500.0); // Phase 1: no lockers
        Random rnd = new Random(seed);
        PopulationFactory pf = population.getFactory();

        int persons = 0, parcels = 0, skipped = 0, outside = 0, index = 0;
        int skippedParcels = 0, outsideParcels = 0, shifted = 0, shiftedParcels = 0;
        for (DeliveryDistrictBuilder.District district : districts) {
            Link depotLink = NetworkUtils.getNearestLinkExactly(drtNetwork, district.depot().coord());
            for (DeliveryDistrictBuilder.PooledStop stop : district.stops()) {
                index++;                     // DBF has no id column, and a pooled stop doesn't
                                              // get one either -> index is the identity
                if (!serviceArea.contains(GF.createPoint(new org.locationtech.jts.geom.Coordinate(
                        stop.coord().getX(), stop.coord().getY())))) {
                    outside++;
                    outsideParcels += stop.totalParcels();
                    continue;
                }
                Link segmentLink = NetworkUtils.getNearestLinkExactly(drtNetwork, stop.coord());
                if (depotLink.getId().equals(segmentLink.getId()) && doorAccess) {
                    String person = SharedUse.PARCEL_PERSON_PREFIX + district.id() + "_" + index;
                    java.util.Optional<Link> shift = shiftedDoorLink(drtNetwork, depotLink, stop.coord());
                    if (shift.isPresent()) {
                        shifted++;
                        shiftedParcels += stop.totalParcels();
                        LOG.info("parcel stop {} ({}): door link {} is the depot link - shifted to {} ({} m from"
                                        + " the address)", index, person, segmentLink.getId(), shift.get().getId(),
                                String.format(java.util.Locale.ROOT, "%.1f", distance(shift.get(), stop.coord())));
                        segmentLink = shift.get();
                    } else {
                        LOG.error("parcel stop {} ({}): door link {} is the depot link and no routable neighbour link"
                                        + " lies within {} m of the address {} - dropped ({} parcels)", index, person,
                                segmentLink.getId(), hagrid.lausitz.drt.stops.DrtStops.DOOR_SHIFT_MAX_M, stop.coord(),
                                stop.totalParcels());
                    }
                }
                if (depotLink.getId().equals(segmentLink.getId())) {
                    skipped++;                       // DefaultPassengerRequestValidator rejects from==to
                    skippedParcels += stop.totalParcels();
                    LOG.warn("parcel stop {} snaps to its depot link {} - skipped", index,
                            depotLink.getId());
                    continue;
                }

                // M2 (segment-split): a pooled stop can carry more parcels than a Shared-Use
                // vehicle has slots (PARCEL_SLOTS=20) - such a 2D load could never fit and would
                // be undeliverable-by-construction. Split into >=1 sub-loads of <=20 parcels
                // each, all visiting the same physical depot/stop point (dense point -> multiple
                // visits).
                List<Integer> subLoads = splitLoad(stop.totalParcels());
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
                            + rnd.nextDouble() * (SharedUse.SUBMIT_TO_S - SharedUse.SUBMIT_FROM_S));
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
                }
            }
        }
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
     * routable, the DRT network is strongly connected after {@code MultimodalNetworkCleaner}), the one nearest
     * to the address {@code address} (ties: smallest link id), if it lies within
     * {@code DrtStops.DOOR_SHIFT_MAX_M}. Deterministic.
     */
    static java.util.Optional<Link> shiftedDoorLink(Network drtNetwork, Link depotLink, org.matsim.api.core.v01.Coord address) {
        java.util.Set<Link> candidates = new java.util.LinkedHashSet<>();
        for (org.matsim.api.core.v01.network.Node n : List.of(depotLink.getFromNode(), depotLink.getToNode())) {
            candidates.addAll(n.getInLinks().values());
            candidates.addAll(n.getOutLinks().values());
        }
        candidates.removeIf(l -> l.getId().equals(depotLink.getId()) || !drtNetwork.getLinks().containsKey(l.getId()));
        return candidates.stream()
                .filter(l -> distance(l, address) <= hagrid.lausitz.drt.stops.DrtStops.DOOR_SHIFT_MAX_M)
                .min(java.util.Comparator.comparingDouble((Link l) -> distance(l, address))
                        .thenComparing(l -> l.getId().toString()));
    }

    private static double distance(Link l, org.matsim.api.core.v01.Coord c) {
        return org.matsim.core.utils.geometry.CoordUtils.distancePointLinesegment(
                l.getFromNode().getCoord(), l.getToNode().getCoord(), c);
    }
}
