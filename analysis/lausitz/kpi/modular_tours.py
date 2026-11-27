# -*- coding: utf-8 -*-
"""Per-tour view of a Kapsel-Tausch (1d) run, read from its `modularTour` events.

`modular_tour_stats.csv` (extract_modular) holds the day's totals only. The events of the
last iteration say, for every tour that left: who drove it, when it was dispatched, when
the capsule was aboard, every stop, and when the vehicle was a passenger vehicle again.
That is what the tab's hourly charts, depot comparison and tour table are drawn from.

An excursion on one vehicle (ModularTourEvent, ModularOptimizer):

    DISPATCHED            the dispatcher hands the tour to an idle vehicle; carries the
                          tour's parcels, the planned approach+return km (deadheadMeters),
                          the planned round km (serviceMeters) and both duration estimates
    ... drive to the depot, swap the passenger module for the capsule ...
    SWAP_DONE   (1st)     capsule aboard
    STOP_SERVED (n times) one delivery stop done; `parcels` = parcels of that stop
    ... drive back, swap the capsule for the passenger module ...
    SWAP_DONE   (2nd) + COMPLETED

Three sections follow from those marks and add up to the tour's duration:
approach (DISPATCHED -> capsule aboard, incl. the swap), delivery (-> last stop served),
return (-> COMPLETED, incl. the swap back).

Only tours with a DISPATCHED event are tours here: PLANNED and EXPIRED carry no vehicle
and are not in the drt stream, and the day's losses are the business of extract_modular.

The depot is the tour id without its running number (`ModularTourConverter`:
tourId = carrierId + "_t" + index, one carrier per depot district).

Hours of the day follow the arm-wide convention of parcel_counts: a stop belongs to the
hour its MODULAR_FREIGHT_STOP task STARTS in (STOP_SERVED fires when it ends). A served
stop without a recorded start is counted in the hour it was served.

Final iteration, like every event-based KPI.
"""
import csv
import re

import events_cache
from common import row

FILE = "kpi_modular_tours.csv"
COLUMNS = ("tour", "district", "vehicle", "dispatched_s", "capsule_on_s", "last_stop_s",
           "completed_s", "stops", "parcels_planned", "parcels_served", "deadhead_km",
           "service_km", "planned_duration_s", "routed_duration_s")

FREIGHT_STOP_TASK_TYPE = "MODULAR_FREIGHT_STOP"
SRC = "modularTour events (modular_tours)"

_RUNNING_NUMBER = re.compile(r"_t\d+$")


def district_of(tour_id):
    return _RUNNING_NUMBER.sub("", tour_id)


def read_tours(drt_cache):
    """One dict per dispatched tour (COLUMNS plus `stop_hours`: [(hour, parcels), ...] and
    `stop_points`: [{"link", "start_s", "served_s", "parcels"}, ...] in serving order), in
    dispatch order. Link and start of a stop come from its MODULAR_FREIGHT_STOP task start
    and are None when that was not recorded."""
    tours, stop_start = {}, {}
    with open(drt_cache, "r", encoding="utf-8") as f:
        for line in f:
            is_tour = 'type="modularTour"' in line
            if not is_tour and FREIGHT_STOP_TASK_TYPE not in line:
                continue
            a = events_cache.parse_attrs(line)
            t = float(a["time"])
            if not is_tour:
                if a.get("type") == "dvrpTaskStarted":
                    stop_start[a.get("dvrpVehicle")] = (t, a.get("link"))
                continue
            phase, tid = a.get("phase"), a.get("tourId")
            if phase == "DISPATCHED":
                tours.setdefault(tid, {
                    "tour": tid, "district": district_of(tid), "vehicle": a.get("vehicle"),
                    "dispatched_s": t, "capsule_on_s": None, "last_stop_s": None,
                    "completed_s": None, "stops": 0,
                    "parcels_planned": int(a.get("parcels", 0)), "parcels_served": 0,
                    "deadhead_km": float(a.get("deadheadMeters", 0.0)) / 1000.0,
                    "service_km": float(a.get("serviceMeters", 0.0)) / 1000.0,
                    "planned_duration_s": float(a.get("plannedDurationS", 0.0)),
                    "routed_duration_s": float(a.get("routedDurationS", 0.0)),
                    "stop_hours": [], "stop_points": []})
                continue
            tour = tours.get(tid)
            if tour is None:
                continue
            if phase == "SWAP_DONE":
                if tour["capsule_on_s"] is None:
                    tour["capsule_on_s"] = t
            elif phase == "STOP_SERVED":
                n = int(a.get("parcels", 0))
                start, link = stop_start.pop(a.get("vehicle"), (None, None))
                tour["stop_points"].append({"link": link, "start_s": start, "served_s": t,
                                            "parcels": n})
                tour["stops"] += 1
                tour["parcels_served"] += n
                tour["last_stop_s"] = t
                tour["stop_hours"].append((int((t if start is None else start) // 3600), n))
            elif phase == "COMPLETED":
                tour["completed_s"] = t
    return sorted(tours.values(), key=lambda x: (x["dispatched_s"], x["tour"]))


def _sections(tour):
    """(approach_s, delivery_s, return_s) of a completed tour, None otherwise. A tour
    without stops has no delivery section: its capsule time counts as return."""
    if tour["completed_s"] is None or tour["capsule_on_s"] is None:
        return None
    on = tour["capsule_on_s"]
    last = tour["last_stop_s"] if tour["last_stop_s"] is not None else on
    return (on - tour["dispatched_s"], last - on, tour["completed_s"] - last)


def sections(tour):
    return _sections(tour)


def kpi_rows(tours):
    """Run-level rows. Durations describe COMPLETED tours only (a tour still out when the
    events end has no duration); the source says how many of the dispatched ones that is."""
    if not tours:
        return []
    done = [t for t in tours if t["completed_s"] is not None]
    basis = "{} of {} dispatched tours completed".format(len(done), len(tours))
    rows = []
    if done:
        dur = [t["completed_s"] - t["dispatched_s"] for t in done]
        n = float(len(done))
        src = SRC + ": " + basis
        rows += [
            row("modular", "tour_duration_mean_h", sum(dur) / n / 3600.0, "h",
                src + "; DISPATCHED to COMPLETED, both swaps included"),
            row("modular", "tour_duration_max_h", max(dur) / 3600.0, "h", src),
            row("modular", "tour_last_completion_s", max(t["completed_s"] for t in done), "s",
                src),
        ]
        sec = [_sections(t) for t in done]
        # the three sections add up to the duration only if every completed tour has them
        if all(s is not None for s in sec):
            rows += [
                row("modular", "tour_approach_h_mean", sum(s[0] for s in sec) / n / 3600.0,
                    "h", src + "; DISPATCHED to capsule aboard (first SWAP_DONE)"),
                row("modular", "tour_delivery_h_mean", sum(s[1] for s in sec) / n / 3600.0,
                    "h", src + "; capsule aboard to the last STOP_SERVED"),
                row("modular", "tour_return_h_mean", sum(s[2] for s in sec) / n / 3600.0,
                    "h", src + "; last STOP_SERVED to COMPLETED (drive back and swap)"),
            ]
    rows += [
        row("modular", "parcels_per_tour_mean",
            sum(t["parcels_planned"] for t in tours) / float(len(tours)), "parcels",
            SRC + ": planned parcels of the dispatched tours"),
        row("modular", "stops_served", sum(t["stops"] for t in tours), "stops",
            SRC + ": STOP_SERVED events"),
        row("modular", "tour_first_dispatch_s", min(t["dispatched_s"] for t in tours), "s", SRC),
    ]
    return rows


#: Tolerance of the tour-hour identity: modular_tour_stats.csv is written with limited digits.
IDENTITY_TOLERANCE_H = 0.001


def identity_rows(tours, day_hours):
    """[] when the durations of the completed tours add up to the day's
    `freight_vehicle_hours` (modular_tour_stats.csv: completedAt - dispatchedAt over the
    tours dispatched and completed), else one meta row with the gap in hours (events minus
    stats). Both are the same events seen twice, so on a real run they agree; a gap means the
    event stream and the stats file do not belong to the same iteration or one is truncated,
    and then the tour table and the day totals of the tab do not describe the same day.
    `day_hours` None (no stats row) gives nothing to compare."""
    if day_hours is None:
        return []
    done = [t["completed_s"] - t["dispatched_s"] for t in tours if t["completed_s"] is not None]
    gap = sum(done) / 3600.0 - float(day_hours)
    if abs(gap) <= IDENTITY_TOLERANCE_H:
        return []
    return [row("meta", "modular_tour_hours_gap_h", gap, "h",
                SRC + ": sum of the durations of the %d completed tours minus "
                "freight_vehicle_hours (modular_tour_stats); should be 0" % len(done))]


def _ts(series, hour, value, unit):
    return {"series": series, "hour": hour, "value": value, "unit": unit}


def hourly_series(tours):
    """kpi_timeseries rows: tours dispatched and completed, stops and parcels per hour.
    `parcels_delivered` is the series name the Cargo-Hitching arm uses for the same thing,
    `freight_service_stops` the one of the van arms."""
    out, disp, comp, stops, parcels = [], {}, {}, {}, {}
    for t in tours:
        h = int(t["dispatched_s"] // 3600)
        disp[h] = disp.get(h, 0) + 1
        if t["completed_s"] is not None:
            h = int(t["completed_s"] // 3600)
            comp[h] = comp.get(h, 0) + 1
        for h, n in t["stop_hours"]:
            stops[h] = stops.get(h, 0) + 1
            parcels[h] = parcels.get(h, 0) + n
    for name, d, unit in (("modular_tours_dispatched", disp, "tours/h"),
                          ("modular_tours_completed", comp, "tours/h"),
                          ("parcels_delivered", parcels, "parcels/h"),
                          ("freight_service_stops", stops, "stops/h")):
        out += [_ts(name, h, d[h], unit) for h in sorted(d)]
    return out


def _cell(v):
    if v is None:
        return ""
    if isinstance(v, float):
        return "{:.6g}".format(v)
    return v


def write(tours, meta, out_file):
    with open(out_file, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["run_id"] + list(COLUMNS))
        for t in tours:
            w.writerow([meta.run_id] + [_cell(t[c]) for c in COLUMNS])
