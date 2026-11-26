# -*- coding: utf-8 -*-
"""ONE set of parcel counts for all three Lausitz arms (audit EMI-05, KPI-05,
RND-04; Task A13, 2026-11-18).

Four numbers, the same meaning in every arm:

    offered            angeboten  -- the parcel demand of the day
    assigned           zugeteilt  -- planned onto a vehicle / request
    delivered          zugestellt -- a stop that actually STARTED for it
    delivered_on_time  fristgerecht zugestellt -- that stop started by 21:00

    offered >= assigned >= delivered >= delivered_on_time

and the KPIs built from them, in every arm and every script:

    delivery_rate      = delivered_on_time / offered
    non_delivery_rate  = 1 - delivery_rate
    parcels_late       = delivered - delivered_on_time
    emissions per parcel divide by `delivered`

Before this module each arm carried its own rate on its own basis (Baseline:
carrier attributes, i.e. jsprit's plan; 1c: handler counters; 1d: dwell END of
the stop), so the same KPI name meant three things.

Where each number comes from
----------------------------
baseline   offered  = carrier attribute numberOfParcels (fallback: the
                      carrier's services) -- the demand incl. jsprit-unassigned
           assigned = capacityDemand of the services in the selected plan's tours
           delivered = `Freight service starts` events (CarrierServiceStartEvent,
                      events_cache stream `freight_service`), deduplicated per
                      carrier + service id, parcels = capacityDemand. A service
                      that was planned but never started counts in `assigned` only.
shareduse  offered  = parcels_offered from the preprocessing provenance file
           drt channel: assigned = load of the parcel persons whose request was
                      scheduled (`PassengerRequest scheduled`), delivered = load of
                      those dropped off (`passenger dropped off`, the stop start);
                      the load is the `parcels=` entry of the request's `load`
                      attribute (= ParcelAttributes.loads on the Java side)
           walk_legacy channel (v1 runs only): parcels MATSim walked to their
                      destination, confirmed as in extract_shareduse (output_trips
                      walkers == handler's never-submitted segments). Counted in
                      `assigned` AND `delivered` of that channel; on time when
                      every walk arrived by 21:00.
modular    offered  = parcels_demand, assigned = parcels_planned
                      (modular_tour_stats.csv)
           delivered = STOP_SERVED parcels; the stop START is the
                      `dvrpTaskStarted` event of the vehicle's MODULAR_FREIGHT_STOP
                      task that STOP_SERVED closes (STOP_SERVED fires at the
                      dwell end and keeps that timestamp).

A source that is missing gives None for the numbers it feeds and
source_complete=False -- never 0 (an old event cache without the
freight_service stream says "missing", not "nothing was delivered").
"""
from pathlib import Path
from typing import NamedTuple, Optional

import events_cache
import pax_only
import run_paths
from common import row
from parse_checks import MissingColumnError

#: 21:00, the delivery deadline of all three arms. Mirrors the Java single
#: source of truth hagrid.lausitz.DeliveryDay.END_S (same mirroring convention
#: as pax_only.PARCEL_PREFIX); test_parcel_counts pins the two against each other.
DELIVERY_DAY_END_S = 21 * 3600.0

ARMS = ("baseline", "shareduse", "modular")
CHANNELS = ("drt", "walk_legacy")

#: Mirrors Java hagrid.lausitz.modular.Modular.FREIGHT_STOP_TASK_TYPE.
FREIGHT_STOP_TASK_TYPE = "MODULAR_FREIGHT_STOP"
PROVENANCE_SUFFIX = "_parcel_demand_provenance.csv"


class ParcelCounts(NamedTuple):
    offered: Optional[int]
    assigned: Optional[int]
    delivered: Optional[int]
    delivered_on_time: Optional[int]
    source_complete: bool
    #: shareduse only: {channel: {"assigned", "delivered", "delivered_on_time"}}
    by_channel: Optional[dict] = None
    #: why a number is None (ASCII), empty when source_complete
    missing: tuple = ()


def invariant_holds(pc):
    """offered >= assigned >= delivered >= delivered_on_time over the numbers
    that are known; None when fewer than two are known."""
    known = [v for v in (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time)
             if v is not None]
    if len(known) < 2:
        return None
    return all(a >= b for a, b in zip(known, known[1:]))


def _is_on_time(t):
    return t <= DELIVERY_DAY_END_S


def _sum_known(values):
    return None if any(v is None for v in values) else sum(values)


# --------------------------------------------------------------------------- streams

def _resolve_streams(run_dir, prefix, streams):
    if streams is not None:
        return streams
    run_dir = Path(run_dir)
    if (run_dir / (prefix + events_cache.EVENTS_SUFFIX)).exists() \
            or events_cache.has_any_cache(run_dir, prefix):
        return events_cache.ensure_streams(run_dir, prefix)
    reason = "no events file and no event cache"
    return events_cache.CacheStreams({n: None for n in events_cache.STREAMS},
                                     {n: reason for n in events_cache.STREAMS})


def _stream(streams, name):
    """(path, reason): the stream's cache file or None plus why."""
    p = streams.paths.get(name)
    if p is None:
        return None, name + " event stream missing: " + streams.missing.get(name, "unknown")
    return p, None


def _lines(path, needles):
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            if any(n in line for n in needles):
                yield line


# --------------------------------------------------------------------------- baseline

def _baseline(run_dir, prefix, streams):
    import carriers_parse
    missing = []
    offered = assigned = None
    demand = {}
    f = Path(run_dir) / (prefix + ".output_carriers.xml.gz")
    try:
        carriers = carriers_parse.parse_carriers(f)
    except MissingColumnError:  # a broken input aborts, it is not an absent source
        raise
    except Exception as e:  # noqa: BLE001 - a missing source is a None, not a crash
        carriers = None
        missing.append("carriers XML unreadable (" + type(e).__name__ + ")")
    if carriers is not None:
        offered = 0
        assigned = 0
        for c in carriers:
            if "numberOfParcels" in c.attrs:
                offered += carriers_parse.attr_int(c.attrs, "numberOfParcels")
            else:
                offered += sum(s.capacity_demand for s in c.services.values())
            planned = {sid for t in c.tours for sid in t.service_ids}
            assigned += sum(c.services[sid].capacity_demand for sid in planned
                            if sid in c.services)
            for sid, s in c.services.items():
                demand[(c.carrier_id, sid)] = s.capacity_demand

    delivered = on_time = None
    path, reason = _stream(streams, "freight_service")
    if path is None:
        missing.append(reason)
    else:
        first = {}
        for ev in events_cache.read_freight_service_starts(path):
            key = (ev.get("carrierId"), ev.get("serviceId"))
            if key not in first or ev["time"] < first[key][0]:
                parcels = ev.get("capacityDemand")
                # No capacityDemand on the event: the carriers XML's service demand, else
                # unknown (None) -- never a guessed 1.
                parcels = int(float(parcels)) if parcels is not None else demand.get(key)
                first[key] = (ev["time"], parcels)
        unknown = sum(1 for _, p in first.values() if p is None)
        if unknown:
            missing.append(str(unknown) + " service start(s) without capacityDemand and "
                           "without a matching carrier service")
        else:
            delivered = sum(p for _, p in first.values())
            on_time = sum(p for t, p in first.values() if _is_on_time(t))
    return ParcelCounts(offered, assigned, delivered, on_time, not missing,
                        missing=tuple(missing))


# --------------------------------------------------------------------------- shareduse

def read_provenance(run_dir, prefix):
    """Preprocessing losses from hagrid-output/<prefix>/ (run_paths: run_metadata.json
    first, then the sibling convention). None when the file is absent (every run
    before 2026-08-26) or unreadable."""
    f = run_paths.hagrid_output_dir(run_dir, prefix) / (prefix + PROVENANCE_SUFFIX)
    try:
        d = {}
        for line in f.read_text(encoding="utf-8").splitlines():
            parts = line.split(";", 1)
            if len(parts) == 2 and parts[0] != "metric":
                d[parts[0]] = int(parts[1].strip())
        return d or None
    except Exception:  # noqa: BLE001
        return None


def _hms(s):
    h, m, sec = str(s).split(":")
    return int(h) * 3600 + int(m) * 60 + float(sec)


def walked_parcel_trips(run_dir, prefix):
    """Parcel persons that reached their destination on foot, from output_trips:
    {person: arrival time [s], or None when the CSV has no dep_time/trav_time}.
    None when the file or its person/main_mode columns are missing."""
    import pandas as pd
    f = Path(run_dir) / (prefix + ".output_trips.csv.gz")
    try:
        df = pd.read_csv(f, sep=";", dtype={"person": str},
                         usecols=lambda c: c in ("person", "main_mode", "dep_time", "trav_time"))
        walk = df[pax_only.parcel_mask(df["person"]) & (df["main_mode"] == "walk")]
    except Exception:  # noqa: BLE001
        return None
    timed = "dep_time" in walk.columns and "trav_time" in walk.columns
    out = {}
    for _, r in walk.iterrows():
        t = _hms(r["dep_time"]) + _hms(r["trav_time"]) if timed else None
        prev = out.get(r["person"], 0.0)
        out[r["person"]] = None if (t is None or prev is None) else max(prev, t)
    return out


def _channel_stats(run_dir, prefix):
    import pandas as pd
    f = Path(run_dir) / (prefix + ".shareduse_channel_stats.csv")
    try:
        return dict(pd.read_csv(f, sep=";").values)
    except Exception:  # noqa: BLE001
        return None


def walk_channel(run_dir, prefix, stats=None):
    """The v1 walk fallback as (parcels, all_on_time, persons), or None when it is
    not CONFIRMED: output_trips must name exactly as many walking parcel persons
    as the handler reports never-submitted segments (extract_shareduse's rule).
    (0, True, 0) when nobody walked; all_on_time is None when the trips carry no
    times."""
    stats = _channel_stats(run_dir, prefix) if stats is None else stats
    if not stats or "parcels_never_submitted" not in stats:
        return None
    walkers = walked_parcel_trips(run_dir, prefix)
    if walkers is None or len(walkers) != int(stats.get("segments_never_submitted", 0)):
        return None
    if any(t is None for t in walkers.values()):
        on_time = None
    else:
        on_time = all(_is_on_time(t) for t in walkers.values())
    return int(stats["parcels_never_submitted"]), on_time, len(walkers)


def _parcel_person(attrs):
    for key in ("person", "personIds", "personId"):
        for pid in (attrs.get(key) or "").split(","):
            if pid.startswith(pax_only.PARCEL_PREFIX):
                return pid
    return None


def _load_parcels(load):
    """`parcels=11` (or `persons=0,parcels=11`) -> 11; None when absent."""
    for part in (load or "").split(","):
        k, _, v = part.partition("=")
        if k.strip() == "parcels":
            return int(float(v))
    return None


def _shareduse_drt(path):
    """(assigned, delivered, on_time, problems) of the DRT channel from the drt stream."""
    load = {}
    scheduled = set()
    dropoff = {}
    problems = []
    for line in _lines(path, (pax_only.PARCEL_PREFIX,)):
        a = events_cache.parse_attrs(line)
        person = _parcel_person(a)
        if person is None:
            continue
        typ = a.get("type")
        if typ == "DrtRequest submitted":
            n = _load_parcels(a.get("load"))
            if n is not None:
                load.setdefault(person, n)
        elif typ == "PassengerRequest scheduled":
            scheduled.add(person)
        elif typ == "passenger dropped off":
            t = float(a["time"])
            if person not in dropoff or t < dropoff[person]:
                dropoff[person] = t
    unknown = sorted((scheduled | set(dropoff)) - set(load))
    if unknown:
        problems.append(str(len(unknown)) + " parcel person(s) without a load on their "
                        "DrtRequest submitted event")
        return None, None, None, problems
    assigned = sum(load[p] for p in scheduled | set(dropoff))
    delivered = sum(load[p] for p in dropoff)
    on_time = sum(load[p] for p, t in dropoff.items() if _is_on_time(t))
    return assigned, delivered, on_time, problems


def _shareduse(run_dir, prefix, streams):
    missing = []
    prov = read_provenance(run_dir, prefix)
    offered = prov.get("parcels_offered") if prov else None
    if offered is None:
        missing.append("parcel_demand_provenance (parcels_offered) missing")

    by_channel = {}
    path, reason = _stream(streams, "drt")
    if path is None:
        missing.append(reason)
        by_channel["drt"] = {"assigned": None, "delivered": None, "delivered_on_time": None}
    else:
        a, d, o, problems = _shareduse_drt(path)
        missing += problems
        by_channel["drt"] = {"assigned": a, "delivered": d, "delivered_on_time": o}

    stats = _channel_stats(run_dir, prefix)
    walk = walk_channel(run_dir, prefix, stats)
    if walk is not None:
        parcels, all_on_time, _ = walk
        by_channel["walk_legacy"] = {"assigned": parcels, "delivered": parcels,
                                     "delivered_on_time": parcels if all_on_time else None}
        if all_on_time is None:
            missing.append("walk_legacy: output_trips has no dep_time/trav_time")
        elif not all_on_time:
            missing.append("walk_legacy: a walk arrived after 21:00 and the per-person "
                           "load of walkers is not in the events")
    elif stats is not None and int(stats.get("segments_never_submitted", 0)):
        missing.append("walk_legacy channel unconfirmed (output_trips walkers != "
                       "segments_never_submitted)")
        by_channel["walk_legacy"] = {"assigned": None, "delivered": None,
                                     "delivered_on_time": None}

    def total(key):
        return _sum_known([c[key] for c in by_channel.values()])
    return ParcelCounts(offered, total("assigned"), total("delivered"),
                        total("delivered_on_time"), not missing, by_channel=by_channel,
                        missing=tuple(missing))


# --------------------------------------------------------------------------- modular

def _modular_stats(run_dir, prefix):
    import pandas as pd
    f = Path(run_dir) / (prefix + ".modular_tour_stats.csv")
    try:
        return dict(pd.read_csv(f, sep=";").values)
    except Exception:  # noqa: BLE001
        return None


def _modular(run_dir, prefix, streams):
    missing = []
    stats = _modular_stats(run_dir, prefix)
    offered = assigned = None
    if stats is None:
        missing.append("modular_tour_stats.csv missing or unreadable")
    else:
        if "parcels_demand" in stats:
            offered = int(stats["parcels_demand"])
        else:
            missing.append("modular_tour_stats.csv has no parcels_demand (pre-2026-08 CSV)")
        if "parcels_planned" in stats:
            assigned = int(stats["parcels_planned"])
        else:
            missing.append("modular_tour_stats.csv has no parcels_planned")

    delivered = on_time = None
    path, reason = _stream(streams, "drt")
    if path is None:
        missing.append(reason)
    else:
        stop_start = {}      # vehicle -> start of the freight stop it is in
        delivered = on_time = unmatched = no_parcels = 0
        for line in _lines(path, (FREIGHT_STOP_TASK_TYPE, "STOP_SERVED")):
            a = events_cache.parse_attrs(line)
            typ = a.get("type")
            if typ == "dvrpTaskStarted" and a.get("taskType") == FREIGHT_STOP_TASK_TYPE:
                stop_start[a.get("dvrpVehicle")] = float(a["time"])
            elif typ == "modularTour" and a.get("phase") == "STOP_SERVED":
                if a.get("parcels") is None:
                    no_parcels += 1
                    stop_start.pop(a.get("vehicle"), None)
                    continue
                n = int(a["parcels"])
                delivered += n
                start = stop_start.pop(a.get("vehicle"), None)
                if start is None:
                    unmatched += 1
                elif _is_on_time(start):
                    on_time += n
        if unmatched:
            missing.append(str(unmatched) + " STOP_SERVED event(s) without a "
                           "MODULAR_FREIGHT_STOP task start on their vehicle")
            on_time = None
        if no_parcels:
            missing.append(str(no_parcels) + " STOP_SERVED event(s) without a parcels "
                           "attribute")
            delivered = on_time = None
    return ParcelCounts(offered, assigned, delivered, on_time, not missing,
                        missing=tuple(missing))


# --------------------------------------------------------------------------- API

def parcel_counts(run_dir, prefix, arm, streams=None):
    """ParcelCounts for one run. `streams` = an events_cache.CacheStreams the
    caller already holds (build_kpis); None resolves them here, which builds a
    missing stream from the events file when there is one."""
    if arm not in ARMS:
        raise ValueError("arm must be one of " + ", ".join(ARMS) + ": " + str(arm))
    streams = _resolve_streams(run_dir, prefix, streams)
    return {"baseline": _baseline, "shareduse": _shareduse,
            "modular": _modular}[arm](run_dir, prefix, streams)


#: The count KPIs kpi_rows emits, in ParcelCounts order (one constant: the coverage test
#: checks these names against coverage.COVERAGE, C10a fix round 1 review M6).
COUNT_KPIS = ("parcels_offered", "parcels_assigned", "parcels_delivered",
              "parcels_delivered_on_time")


def kpi_rows(pc, source):
    """The shared KPI rows of one ParcelCounts (kpi_group "freight"), plus a
    meta flag when a source was missing. A row whose input is None is OMITTED,
    never written as 0."""
    src = "parcel_counts: " + source
    out = []
    for name, v in zip(COUNT_KPIS, (pc.offered, pc.assigned, pc.delivered,
                                    pc.delivered_on_time)):
        if v is not None:
            out.append(row("freight", name, v, "parcels", src))
    if pc.delivered is not None and pc.delivered_on_time is not None:
        out.append(row("freight", "parcels_late", pc.delivered - pc.delivered_on_time,
                       "parcels", src + " (delivered - delivered_on_time, stop start > 21:00)"))
    if pc.delivered_on_time is not None and pc.offered:
        rate = pc.delivered_on_time / pc.offered
        out.append(row("freight", "delivery_rate", rate, "share",
                       src + " (delivered on time / offered; on time = stop start <= 21:00)"))
        out.append(row("freight", "non_delivery_rate", 1.0 - rate, "share",
                       src + " (1 - delivery_rate)"))
    if not pc.source_complete:
        out.append(row("meta", "parcel_counts_incomplete", 1, "flag",
                       source + ": " + "; ".join(pc.missing)))
    if invariant_holds(pc) is False:
        out.append(row("meta", "parcel_counts_invariant_violated", 1, "flag",
                       source + ": offered >= assigned >= delivered >= delivered_on_time "
                       "fails (" + ", ".join(str(v) for v in pc[:4]) + ")"))
    return out
