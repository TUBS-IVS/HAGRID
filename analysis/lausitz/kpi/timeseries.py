# -*- coding: utf-8 -*-
"""Tidy hourly time series per run -> kpi_timeseries.csv
(run_id;series;hour;value;unit). Sources: drt legs CSV (rides, mean wait),
drt rejections CSV, freight service-start cache (stops)."""
import csv
import re
from pathlib import Path

import pandas as pd

import pax_only

RE_TIME = re.compile(r'time="([^"]+)"')


def _ts(series, hour, value, unit):
    return {"series": series, "hour": int(hour), "value": value, "unit": unit}


def _requests(df, time_col):
    """(requestId, t) per row; requestId is NA where the file predates the column,
    which switches the dedup in `extract` off rather than collapsing every row."""
    ids = df["requestId"] if "requestId" in df.columns else pd.Series(pd.NA, index=df.index)
    return pd.DataFrame({"requestId": ids.values, "t": df[time_col].values})


def extract(run_dir, prefix, freight_cache=None):
    run_dir = Path(run_dir)
    rows = []

    # The hourly passenger series must exclude the parcel_ phantom legs, exactly like
    # the pax-only KPI corrections do (pax_only.apply_overrides) -- otherwise the
    # dashboard's charts would contradict its own tiles on a Shared-Use run. On every
    # other scenario the split is a no-op (no parcel-persons exist), so the canonical
    # series stay byte-identical and the *_incl_parcels twins are simply not emitted.
    # Submitted DEMAND per hour = every unique passenger request, served or not
    # (review 2026-10-02 #7: this used to be the served legs alone, re-bucketed
    # by submission time). Served legs carry their submissionTime; a rejected
    # request is only in the rejections file, under its REJECTION time -- that
    # file has no submission time. Deduplicated on requestId, served first:
    # on 88 local runs no passenger request was in both files or rejected twice,
    # so the dedup is a guard, not a correction.
    demand = []   # DataFrames with columns requestId, t

    legs_f = run_dir / (prefix + ".output_drt_legs_drt.csv")
    if legs_f.exists():
        all_legs = pd.read_csv(legs_f, sep=";")
        legs, parcel_legs = pax_only.split_parcels(all_legs, "personId")
        for label, df in (("", legs), (pax_only.INCL_SUFFIX, all_legs)):
            if label and not len(parcel_legs):
                continue
            hour = (df["departureTime"] // 3600).astype(int)
            g = df.groupby(hour)
            for h, n in g.size().items():
                rows.append(_ts("drt_rides" + label, h, int(n), "trips/h"))
            for h, wm in g["waitTime"].mean().items():
                rows.append(_ts("drt_wait_mean" + label, h, float(wm), "s"))

        if "submissionTime" in legs.columns:
            demand.append(_requests(legs, "submissionTime"))

    rej_f = run_dir / (prefix + ".output_drt_rejections_drt.csv")
    if rej_f.exists():
        rej = pd.read_csv(rej_f, sep=";")
        if "personIds" in rej.columns:
            # A chi-starved parcel can be rejected many times over, so unfiltered this
            # series is dominated by parcel retries rather than passenger service.
            rej, _ = pax_only.split_parcels(rej, "personIds", joined=True)
        if len(rej):
            for h, n in (rej["time"] // 3600).astype(int).value_counts().sort_index().items():
                rows.append(_ts("drt_rejections", h, int(n), "requests/h"))
            demand.append(_requests(rej, "time"))

    if demand:
        sub = pd.concat(demand, ignore_index=True)
        if sub["requestId"].notna().all():
            sub = sub.drop_duplicates("requestId", keep="first")
        for h, n in (sub["t"] // 3600).astype(int).value_counts().sort_index().items():
            rows.append(_ts("drt_requests_submitted", h, int(n), "requests/h"))

    trips_f = run_dir / (prefix + ".output_trips.csv.gz")
    if trips_f.exists():
        trips = pd.read_csv(trips_f, sep=";")
        if "modes" in trips.columns and "dep_time" in trips.columns:
            modes = trips["modes"].astype(str)
            feeder = trips[modes.str.contains("drt", na=False) & modes.str.contains("pt", na=False)]
            if len(feeder):
                # dep_time is "HH:MM:SS" (possibly >24h) in MATSim's output_trips.csv, not raw
                # seconds -- convert via to_timedelta before bucketing, same // 3600 as elsewhere.
                dep_s = pd.to_timedelta(feeder["dep_time"], errors="coerce").dt.total_seconds()
                feeder_hour = (dep_s // 3600).dropna().astype(int)
                for h, n in feeder_hour.value_counts().sort_index().items():
                    rows.append(_ts("drt_feeder_trips", h, int(n), "trips/h"))

    if freight_cache is not None and Path(freight_cache).exists():
        counts = {}
        with open(freight_cache, "r", encoding="utf-8") as f:
            for line in f:
                if not ('type="actstart"' in line and 'actType="service"' in line):
                    continue
                m = RE_TIME.search(line)
                if m:
                    h = int(float(m.group(1)) // 3600)
                    counts[h] = counts.get(h, 0) + 1
        for h in sorted(counts):
            rows.append(_ts("freight_service_stops", h, counts[h], "stops/h"))
    return rows


_RE_PERSON = re.compile(r'person="([^"]+)"')
_RE_VEHICLE = re.compile(r'vehicle="([^"]+)"')


def parcel_deliveries(drt_cache, parcels_by_segment):
    """1c: parcel segments loaded per hour (`parcel_segments_picked_up`), dropped off per
    hour (`parcel_segments_delivered`) and, when every delivered segment has a known size,
    the parcels in them (`parcels_delivered`). Loading and drop-off are the
    PersonEntersVehicle / PersonLeavesVehicle of a parcel person on a DRT vehicle -- the
    physical events, unlike the hourly rides, which are bucketed by the hour the request
    was placed. Final iteration. [] on a run without parcel persons.

    `parcels_by_segment`: chi_detour.parcels_by_segment. If a delivered segment is missing
    there the parcel series is left out entirely -- a curve that silently lacks segments
    would read low without saying so."""
    seg, picked, parcels, known = {}, {}, {}, True
    with open(drt_cache, "r", encoding="utf-8") as f:
        for line in f:
            enters = 'type="PersonEntersVehicle"' in line
            if not enters and 'type="PersonLeavesVehicle"' not in line:
                continue
            mp, mv, mt = _RE_PERSON.search(line), _RE_VEHICLE.search(line), RE_TIME.search(line)
            if not (mp and mv and mt):
                continue
            person = mp.group(1)
            if not person.startswith(pax_only.PARCEL_PREFIX) or not mv.group(1).startswith("drt_"):
                continue
            h = int(float(mt.group(1)) // 3600)
            if enters:
                picked[h] = picked.get(h, 0) + 1
                continue
            seg[h] = seg.get(h, 0) + 1
            if person in parcels_by_segment:
                parcels[h] = parcels.get(h, 0) + parcels_by_segment[person]
            else:
                known = False
    rows = [_ts("parcel_segments_picked_up", h, picked[h], "segments/h")
            for h in sorted(picked)]
    rows += [_ts("parcel_segments_delivered", h, seg[h], "segments/h") for h in sorted(seg)]
    if known:
        rows += [_ts("parcels_delivered", h, parcels[h], "parcels/h") for h in sorted(parcels)]
    return rows


def write(series_rows, meta, out_file):
    with open(out_file, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["run_id", "series", "hour", "value", "unit"])
        for r in series_rows:
            v = r["value"]
            w.writerow([meta.run_id, r["series"], r["hour"],
                        "{:.6g}".format(v) if isinstance(v, float) else v, r["unit"]])
