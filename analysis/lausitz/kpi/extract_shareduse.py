# -*- coding: utf-8 -*-
"""Shared-Use KPI rows: channel/delta stats from shareduse_channel_stats.csv
(1c Task 7) plus pax-only corrected passenger KPIs. The stock DRT aggregates
(drt_customer_stats, extract_drt.py) mix parcel_ persons into their
rides/wait numbers on a DRT_SHAREDUSE run, since parcels ride as DVRP
passengers too -- this module re-derives the pax-only numbers straight from
the per-leg CSV instead (D10 of the 1c plan).

Classifier (D10(b)): PARCEL_PREFIX mirrors the Java single source of truth
hagrid.lausitz.shareduse.SharedUse.PARCEL_PERSON_PREFIX exactly. MATSim's
own DRT-legs analysis writer does not serialize a per-leg Goods-load column,
so the personId-prefix predicate is the only classifier signal available
here (the Java side additionally carries the dvrp:load attribute on the
Population -- that is where SharedUseKpiHandler sources its LOAD-weighted
parcel counts, already pre-aggregated for us in shareduse_channel_stats.csv).

Fares (D10(c)) are NOT read here any more (audit KPI-04, Task A14): the
legs CSV's `fareForLeg` column is filled only by MATSim's own
DrtFareHandler, HAGRID prices through PtAndDrtFareModule, so the column is 0
on every run and the old `fare_not_configured` flag fired on every 1c run
although fares were charged. Revenue now comes from the personMoney events
(revenue.py, wired through extract_drt), passengers only, with the parcel
persons' payments as the separate diagnostic `fare_revenue_parcel_persons`.

D10(a) system/freight_veh_km is deliberately NOT emitted (deferred, see the
Task 8 report): the legs CSV's travelDistance_m is a per-PERSON trip
distance (pickup to dropoff), not a vehicle-km. When a pax and a parcel are
pooled aboard the same vehicle for an overlapping segment -- the entire
point of shared-use -- each gets its own leg row with its own
travelDistance_m, so naively summing parcel-leg distances would double-count
vehicle-km already attributed to the pax side whenever they overlap. A
correct decomposition needs per-link, per-identity occupancy reconstruction
(which link segments had a parcel aboard, not just how many riders);
geometry.reconstruct_drt_paths only tracks an occupancy COUNT per link, not
rider identity, so extending it is exactly the kind of new events-parsing
project the task brief says to avoid here.
"""
import gzip
import xml.etree.ElementTree as ET
from pathlib import Path

import pandas as pd

import parcel_counts
import pax_only
from common import row
from pax_only import PARCEL_PREFIX  # noqa: F401  (re-exported; canonical def lives there)

# Task 10: mirrors the Java single source of truth hagrid.lausitz.shareduse.SharedUse
# .LOAD_ATTRIBUTE exactly (same precedent as PARCEL_PREFIX above mirroring PARCEL_PERSON_PREFIX).
_LOAD_ATTRIBUTE = "dvrp:load:parcels"


def has_shareduse_stats(run_dir, meta):
    # MATSim writes run outputs run-ID-prefixed, so the handler's CSV lands as
    # "{prefix}.shareduse_channel_stats.csv" (e.g. DRT_SHAREDUSE_..._suchi0.shareduse_channel_stats.csv),
    # NOT a bare "shareduse_channel_stats.csv". Match the real filename or the extractor
    # is silently skipped on every real run.
    return (Path(run_dir) / (meta.prefix + ".shareduse_channel_stats.csv")).exists()


def extract(run_dir, prefix, streams=None):
    """`streams`: the events_cache.CacheStreams build_kpis holds (None resolves
    them in parcel_counts)."""
    run_dir = Path(run_dir)
    rows = []

    stats = dict(pd.read_csv(run_dir / (prefix + ".shareduse_channel_stats.csv"), sep=";").values)

    # I1: export ALL of the handler's segment counters, not just a 7-metric
    # subset -- the delivered/delivered_late/window_expired/pending decomposition
    # is the honest delta accounting and must reach kpis_long. Every read is
    # tolerant (stats.get): old CSVs from finished runs lack the newer keys
    # (injected/never_submitted/delivered_late/delivery_rate_total), and a
    # missing key must drop ONE row, never KeyError the extractor.
    def stat(kpi_group, name, cast, unit):
        if name in stats:
            rows.append(row(kpi_group, name, cast(stats[name]), unit,
                            "shareduse_channel_stats"))

    # segment counters + rates (kpi_group "channel")
    stat("channel", "segments_injected", int, "segments")
    stat("channel", "segments_submitted", int, "segments")
    stat("channel", "segments_never_submitted", int, "segments")
    stat("channel", "segments_delivered", int, "segments")
    stat("channel", "segments_delivered_late", int, "segments")
    stat("channel", "segments_window_expired", int, "segments")
    stat("channel", "segments_pending_open", int, "segments")
    stat("channel", "segments_rejected_final", int, "segments")
    stat("channel", "segments_pending_eod", int, "segments")
    # M6 χ-gate instrumentation. These answer "does the χ threshold bind at all", which
    # segments_rejected_final CANNOT: a χ-blocked parcel is never terminally rejected, it
    # retries until its window closes and then drops with no event, landing in
    # segments_window_expired next to segments that failed for unrelated reasons. Absent from
    # every run before 2026-07-29, hence tolerant (stat()) like the rest.
    # chi_blocked_insertion_attempts counts EVALUATIONS (many per request per dispatch round),
    # so it is an order-of-magnitude signal only -- never use it as a rate denominator.
    stat("channel", "chi_blocked_insertion_attempts", int, "attempts")
    stat("channel", "chi_blocked_segments", int, "segments")
    stat("channel", "segments_window_expired_chi_blocked", int, "segments")
    # Lausitz v2 B9 (spec 2026-11-17 section 4.13 SU-01): exact-stage evaluations whose per-leg and
    # marginal chi value differ by > 60 s. Written by the handler under chiGateForm=marginal ONLY;
    # absent (legs, every older run) -> no row, never 0 (a 0 would claim both forms agree).
    if "chi_form_divergence_over_60s" in stats:
        rows.append(row("channel", "chi_form_divergence_over_60s",
                        int(stats["chi_form_divergence_over_60s"]), "evaluations",
                        "shareduse_channel_stats (chiGateForm=marginal only; exact-stage "
                        "evaluations with |legs - marginal| > 60 s, not a segment count)"))
    stat("channel", "undelivered_rate", float, "share")
    stat("channel", "delivery_rate_total", float, "share")
    stat("channel", "share_channel_door", float, "share")
    stat("channel", "share_channel_locker", float, "share")
    # parcel counts (kpi_group "freight")
    stat("freight", "parcels_injected", int, "parcels")
    stat("freight", "parcels_submitted", int, "parcels")
    stat("freight", "parcels_never_submitted", int, "parcels")
    # The handler's own `parcels_delivered` (DRT-borne, within the person's window) is
    # NOT exported under that name any more (Task A13): `parcels_delivered` is the
    # parcel_counts number of all three arms (incl. the walk channel). Its
    # `parcels_delivered_late` (dropped off after the person's OWN window) is exported as
    # `parcels_delivered_after_window` (final review): `parcels_late` is the parcel_counts
    # row (stop start after 21:00), a different measure, and the two names were too close.
    if "parcels_delivered_late" in stats:
        rows.append(row("freight", "parcels_delivered_after_window",
                        int(stats["parcels_delivered_late"]), "parcels",
                        "shareduse_channel_stats parcels_delivered_late -- dropped off after "
                        "the parcel person's own window (not parcels_late: stop start > 21:00)"))
    stat("freight", "parcels_undelivered", int, "parcels")

    # Zustellquote (Task A13, audit EMI-05/KPI-05): delivery_rate / parcels_delivered /
    # parcels_late kommen aus parcel_counts -- EINE Definition in allen drei Armen
    # (fristgerecht zugestellt / angeboten, fristgerecht = Stoppbeginn <= 21:00; hier der
    # Dropoff der Paket-Person). delivery_rate_total bleibt als Handler-Zahl stehen, ist
    # aber NICHT dieselbe Kennzahl (DRT-getragener Anteil an der injizierten Menge).
    rows.extend(_delivery_rate_rows(run_dir, prefix, stats, streams))

    # C1 delay rename: the handler now writes mean_time_to_delivery_s (in-window
    # deliveries only) and OMITS the line when nothing was delivered -- never
    # re-materialize a 0.0 pseudo-result here. Legacy CSVs carry the old
    # mean_delivery_delay_s key instead; emit it under the NEW name so the
    # kpis_long schema is uniform across old and new runs -- BUT (review pass):
    # the OLD handler wrote `mean_delivery_delay_s;0.0` even with ZERO deliveries
    # (the chi=0 probe case the C1 fix kills), and its value included late
    # deliveries. So the legacy fallback (a) skips the row when the same CSV
    # says nothing was delivered, and (b) carries an honest pre-I1 source label
    # instead of claiming in-window-only semantics it never had.
    if "mean_time_to_delivery_s" in stats:
        rows.append(row("freight", "mean_time_to_delivery_s",
                        float(stats["mean_time_to_delivery_s"]), "s",
                        "shareduse_channel_stats (delivered in-window only, right-censored)"))
    elif "mean_delivery_delay_s" in stats and int(stats.get("parcels_delivered", 0)) > 0:
        rows.append(row("freight", "mean_time_to_delivery_s",
                        float(stats["mean_delivery_delay_s"]), "s",
                        "shareduse_channel_stats (legacy mean_delivery_delay_s, "
                        "pre-I1 semantics: incl. late deliveries, right-censored)"))

    pax_rides = None

    legs_f = run_dir / (prefix + ".output_drt_legs_drt.csv")
    if legs_f.exists():
        legs = pd.read_csv(legs_f, sep=";")
        pax, _parcel = pax_only.split_parcels(legs, "personId")
        pax_rides = int(len(pax))
        rows += depot_wait_rows(_parcel)

        rows.append(row("passenger", "drt_rides_pax_only", pax_rides,
                         "trips", "output_drt_legs pax-filter"))
        if len(pax):
            # Guard against an empty pax slice: pandas .mean()/.median() on
            # zero rows return NaN, which must never be emitted as a KPI
            # (mirrors extract_freight's avg_max_load NaN guard). Every column
            # below is also presence-guarded: the legs CSV schema varies across
            # MATSim versions, and a missing column must drop ONE KPI, never
            # abort the extractor.
            rows += [
                row("passenger", "wait_mean_pax_only",
                    float(pax["waitTime"].mean()), "s", "output_drt_legs pax-filter"),
                row("passenger", "wait_median_pax_only",
                    float(pax["waitTime"].median()), "s", "output_drt_legs pax-filter"),
                # NB estimator: pandas re-derivation over the same served-leg population as
                # MATSim's percentage_WT_below_*; both count STRICTLY below the threshold
                # (`<`, audit KPI-03), so a ride waiting exactly 600 / 900 s is in neither.
                row("passenger", "wait_p95_pax_only",
                    float(pax["waitTime"].quantile(0.95)), "s", "output_drt_legs pax-filter"),
                row("passenger", "wait_below_10min_pax_only",
                    float((pax["waitTime"] < 600).mean()), "share", "output_drt_legs pax-filter"),
                row("passenger", "wait_below_15min_pax_only",
                    float((pax["waitTime"] < 900).mean()), "share", "output_drt_legs pax-filter"),
            ]
            if "inVehicleTravelTime" in legs.columns:
                rows.append(row("passenger", "in_vehicle_time_mean_pax_only",
                                 float(pax["inVehicleTravelTime"].mean()), "s",
                                 "output_drt_legs pax-filter"))
            if "travelDistance_m" in legs.columns:
                rows.append(row("passenger", "drt_trip_distance_mean_pax_only",
                                 float(pax["travelDistance_m"].mean()) / 1000.0, "km",
                                 "output_drt_legs pax-filter"))
                if "directTravelDistance_m" in legs.columns:
                    direct_mean = float(pax["directTravelDistance_m"].mean())
                    if direct_mean > 0:
                        # Same ratio-of-means form as extract_drt's detour_factor
                        # (distance_m_mean / directDistance_m_mean), not a mean of ratios.
                        rows.append(row("passenger", "detour_factor_pax_only",
                                         float(pax["travelDistance_m"].mean()) / direct_mean,
                                         "ratio", "output_drt_legs pax-filter"))

    rows += _rejection_rows(run_dir, prefix, pax_rides)
    rows += _district_rows(run_dir, prefix)
    return rows


def depot_wait_rows(parcel_legs):
    """How long a parcel segment waits at the depot for a vehicle: `waitTime` of the parcel
    persons' DRT legs = loading minus submission. Segments are submitted 07:30-10:00
    (SharedUse.SUBMIT_FROM_S/TO_S) and loaded whenever the gate finds a vehicle, so this is
    where a late delivery comes from -- the ride itself takes minutes. Final iteration;
    only segments that were loaded have a leg, so an expired segment is not in here."""
    if not len(parcel_legs) or "waitTime" not in parcel_legs.columns:
        return []
    w = parcel_legs["waitTime"].astype(float)
    src = ("output_drt_legs parcel legs: waitTime = loading - submission at the depot; "
           "loaded segments only")
    return [row("freight", "parcel_depot_wait_median_s", float(w.median()), "s", src),
            row("freight", "parcel_depot_wait_mean_s", float(w.mean()), "s", src),
            row("freight", "parcel_depot_wait_p90_s", float(w.quantile(0.9)), "s", src),
            row("freight", "parcel_depot_wait_over_60min_share", float((w > 3600.0).mean()),
                "share", src)]


def _district_rows(run_dir, prefix):
    """Task 10 (spec 2026-08-17, "make the idealisations measurable"): per-district catchment
    size for 1c. Unlike 1d there are no MATSim freight Carriers here at all -- ParcelAgentGenerator
    turns each pooled stop's sub-load into a dummy PARCEL-PERSON instead, carrying a "district"
    person attribute and a dvrp:load:parcels load (one person = one pooled-stop sub-load = one
    segment, the M2 segment-split convention). This is the "parcel persons" half of the brief's
    "routed carriers / parcel persons" instruction -- 1d reads carriers (extract_modular), 1c
    reads the final population instead, because that is where 1c's per-district identity lives.

    district_segments_<id> is a PERSON count (one row per segment); district_parcels_<id> is the
    summed dvrp:load:parcels load. Degrades to NO rows (not a meta flag) when
    output_plans.xml.gz is missing/unreadable -- same additive-metric tolerance as
    extract_modular's carriers-XML counterpart; a run with zero parcel-persons (no Shared-Use
    demand at all) also yields no rows, which is the correct "nothing to report" answer, not a
    degraded one.
    """
    plans_path = Path(run_dir) / (prefix + ".output_plans.xml.gz")
    parcels_by_district = {}
    segments_by_district = {}
    try:
        with gzip.open(plans_path, "rb") as f:
            for _, el in ET.iterparse(f):
                if not el.tag.endswith("person"):
                    continue
                person_id = el.get("id") or ""
                if not person_id.startswith(pax_only.PARCEL_PREFIX):
                    el.clear()
                    continue
                district = None
                load = 0
                for child in el:
                    if child.tag.endswith("attributes"):
                        for a in child:
                            if not a.tag.endswith("attribute"):
                                continue
                            name = a.get("name")
                            if name == "district":
                                district = (a.text or "").strip()
                            elif name == _LOAD_ATTRIBUTE:
                                try:
                                    load = int(float((a.text or "0").strip()))
                                except ValueError:
                                    load = 0
                el.clear()
                if district is None:
                    continue
                parcels_by_district[district] = parcels_by_district.get(district, 0) + load
                segments_by_district[district] = segments_by_district.get(district, 0) + 1
    except (FileNotFoundError, OSError, ET.ParseError) as e:
        print("[shareduse] district load rows unavailable (output_plans.xml.gz missing or "
              "unreadable): " + str(e).encode("ascii", "replace").decode("ascii"))  # ASCII only
        return []
    rows = []
    # Sorted by district id -- determinism, same convention extract_modular's _district_rows uses.
    for district in sorted(parcels_by_district):
        rows.append(row("freight", "district_parcels_" + district, parcels_by_district[district],
                        "parcels", "output_plans (ParcelAgentGenerator parcel-persons)"))
        rows.append(row("freight", "district_segments_" + district, segments_by_district[district],
                        "segments", "output_plans (ParcelAgentGenerator parcel-persons)"))
    return rows


def _rejection_rows(run_dir, prefix, pax_rides):
    """Pax-only rejection count/rate from the per-request rejections CSV.

    The stock `drt_rejections` (drt_customer_stats) counts every rejected DVRP
    request, and on a Shared-Use run a chi-starved parcel can be rejected many
    times over -- so the stock rejection RATE is not a passenger-service signal
    at all. Filtered by the same parcel predicate, it is again."""
    f = run_dir / (prefix + ".output_drt_rejections_drt.csv")
    if not f.exists():
        return []
    rej = pd.read_csv(f, sep=";")
    if "personIds" not in rej.columns:
        return []
    # joined=True: `personIds` holds one id for a single-person request and a joined
    # list for a grouped one (a pax id can never carry the prefix, so substring is safe).
    pax_rej, _ = pax_only.split_parcels(rej, "personIds", joined=True)
    pax_rejections = int(len(pax_rej))
    out = [row("passenger", "drt_rejections_pax_only", pax_rejections,
               "requests", "output_drt_rejections pax-filter")]
    if pax_rides is not None:
        out.append(row("passenger", "drt_rejection_rate_pax_only",
                        pax_rejections / max(1, pax_rides + pax_rejections),
                        "share", "computed(output_drt_rejections pax-filter)"))
    return out


# --------------------------------------------------------------------------- Zustellquote (2026-08-26)
#
# Was hier repariert wurde: der Handler meldete gleichzeitig `parcels_undelivered;0` und
# `delivery_rate_total;0.9849`. Die fehlenden 1,5 % sind die Pakete, deren DRT-Anfrage nie
# gestellt wurde -- die aber trotzdem ankommen, weil MATSim auf ein Walk-Leg zurueckfaellt (am
# f140-Lauf gemessen: 945 Paket-Personen per drt, 10 per walk, alle 955 enden auf
# parcelDelivery). Die zweite Haelfte liegt ausserhalb des Run-Verzeichnisses: Stopps am eigenen
# Depot-Link werden im Preprocessing verworfen und stehen nur in der Provenance-Datei.
#
# Seit Task A13 bildet parcel_counts die Quote selbst (Fussweg-Kanal `walk_legacy` dort, nach
# derselben Bestaetigungsregel); hier bleibt die Zerlegung in DRT-getragen / zu Fuss /
# Preprocessing-Verlust.

#: Kept for callers of the old name; the definition lives in parcel_counts.
PROVENANCE_SUFFIX = parcel_counts.PROVENANCE_SUFFIX
_read_provenance = parcel_counts.read_provenance


def _delivery_rate_rows(run_dir, prefix, stats, streams=None):
    """Die Zerlegung (DRT-getragen, zu Fuss, Preprocessing-Verlust) plus die gemeinsamen
    parcel_counts-Zeilen (delivery_rate, parcels_delivered, parcels_late, ...)."""
    out = []
    pc = parcel_counts.parcel_counts(run_dir, prefix, "shareduse", streams=streams)
    drt_borne, borne_src = _drt_borne(pc, stats)
    if drt_borne is not None:
        out.append(row("freight", "parcels_drt_borne", drt_borne, "parcels",
                       borne_src + " -- parcels a DRT vehicle carried (dropped off, in or "
                       "after the window; walked parcels excluded)"))
        injected = int(stats.get("parcels_injected", 0))
        if injected:
            out.append(row("freight", "drt_borne_share", drt_borne / injected, "share",
                           "parcels_drt_borne/parcels_injected -- the DRT-carried share. This "
                           "is NOT a delivery rate, because the parcels outside it arrive on "
                           "foot"))

    prov = _read_provenance(run_dir, prefix)
    if prov is not None:
        for key in ("parcels_offered", "parcels_dropped_at_depot_link",
                    "parcels_clipped_outside_area"):
            if key in prov:
                name = "parcels_in_demand" if key == "parcels_offered" else key
                out.append(row("freight", name, prov[key], "parcels",
                               "parcel_demand_provenance (preprocessing)"))
        # B7 provenance (Teilplan B carry, C10a): the dropped / clipped STOPS behind the
        # parcel counts above, and the yard-gate shifts of drtStops=virtual (door access) --
        # those parcels ARE injected (no loss channel); the keys exist only with that switch.
        for key, unit, note in (
                ("stops_dropped_at_depot_link", "stops", "pooled stops on their own depot link, "
                 "dropped (no agent)"),
                ("stops_clipped_outside_area", "stops", "pooled stops outside the DRT area"),
                ("parcels_shifted_from_depot_link", "parcels", "drtStops=virtual: yard-gate "
                 "stops shifted to a neighbour link (<= 200 m), parcels injected"),
                ("stops_shifted_from_depot_link", "stops", "drtStops=virtual: yard-gate stops "
                 "shifted to a neighbour link (<= 200 m)")):
            if key in prov:
                out.append(row("freight", key, prov[key], unit,
                               "parcel_demand_provenance (preprocessing): " + note))

    walk_segments = int(stats.get("segments_never_submitted", 0))
    walk = parcel_counts.walk_channel(run_dir, prefix, stats)
    if walk is not None:
        out.append(row("freight", "parcels_walked", walk[0], "parcels",
                       "shareduse_channel_stats parcels_never_submitted, confirmed against "
                       "output_trips (" + str(walk[2]) + " parcel persons with main_mode=walk) "
                       "-- delivered, but not by the DRT fleet"))
    elif walk_segments:
        walk_persons = parcel_counts.walked_parcel_trips(run_dir, prefix)
        seen = "no" if walk_persons is None else str(len(walk_persons))
        out.append(row("meta", "walk_channel_unconfirmed", 1, "flag",
                       "output_trips reports " + seen + " walking parcel persons, the handler "
                       "reports " + str(walk_segments) + " never-submitted segments -- "
                       "parcels_walked withheld, parcel_counts leaves delivered unknown"))

    out += parcel_counts.kpi_rows(
        pc, "shareduse (provenance + parcel-person request/dropoff events + v1 walk channel)")
    return out


def _drt_borne(pc, stats):
    """(parcels a DRT vehicle carried, source) or (None, None) when unknown.

    Final review: the handler's `parcels_delivered` counts only drop-offs INSIDE the
    person's own window, so a late DRT-borne parcel fell out of the count (and out of the
    emissions slot share, build_kpis._served_quantities). First choice is parcel_counts'
    DRT channel (every dropped-off parcel person, from the drt event stream); without the
    stream, the handler's in-window + after-window counters. A legacy CSV without the
    late counter predates the split: its `parcels_delivered` included late drop-offs.
    Unknown stays unknown (no row; parcel_counts flags the missing stream)."""
    drt = (pc.by_channel or {}).get("drt") or {}
    if drt.get("delivered") is not None:
        return int(drt["delivered"]), "parcel_counts drt channel (dropoff events)"
    if "parcels_delivered" not in stats:
        return None, None
    if "parcels_delivered_late" in stats:
        return (int(stats["parcels_delivered"]) + int(stats["parcels_delivered_late"]),
                "shareduse_channel_stats parcels_delivered + parcels_delivered_late "
                "(in-window + after-window)")
    return (int(stats["parcels_delivered"]),
            "shareduse_channel_stats parcels_delivered (legacy CSV without the late split: "
            "includes late drop-offs)")
