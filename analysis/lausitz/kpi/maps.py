# -*- coding: utf-8 -*-
"""DRT map layers -> a compact `map_data` dict (v2 KPI dashboard, Plan D
Task 6). render_maps.py (Task 8) turns this dict into Leaflet; this module
is data-layer only -- no rendering, no JS.

build_map_data() assembles:
  - drt.vehicles: per-vehicle tour polylines, bucketed by occupancy level
    (reuses geometry.py's polyline_runs/simplify_latlon_m --
    Task 4/5), plus per-vehicle numbered pickup/dropoff stops.
  - drt.pu / drt.do: fleet-wide pickup/dropoff points of the PASSENGER legs,
    the source of the "Heatmap Einstiege/Ausstiege" layers (optionally
    downsampled via the legacy n_sample lever). Parcel legs of a Shared-Use
    run are left out here and kept in the per-vehicle stops above.
  - drt.service_area / drt.depots: optional layers, each independently and
    gracefully omitted (ASCII console note, never a raise) when their source
    file/library is missing -- ports of build_drt_dashboard.py:247-299. There
    is no rail-stop layer.
  - drt.cap: DRT vehicle capacity, read from the `system/drt_vehicle_capacity`
    KPI in kpis_long.csv (extract_drt sources it from the DVRP fleet file);
    DEFAULT_CAP only when that KPI is absent, which means the fleet file was
    not found for this run.
  - drt.modular_contaminated: bool, read from kpis_long.csv the same way as
    drt.cap -- True when the `meta/modular_contaminated_kpis` marker row is
    present (Task 3/4, METHODS-LOG 2.14). render_maps.py's vehicle layer uses
    it to add one legend caption line: on a 1d MODULAR run the freight
    excursions on a passenger vehicle are occupancy-0, so they render on the
    map exactly like an ordinary empty DRT drive.
  - center: mean of whatever WGS84 points are available, falling back to
    Hoyerswerda.
  - lmd: always present; stays `{}` unless a `fev` (FreightEvents) is
    supplied (Task 7), in which case it is filled with tours/stops/heat/
    depots built from `fev` + `carriers` + `excluded` + `link_geo`:
      - tours: per freight vehicle in fev.veh_links, resolved to a
        (provider, carrier) via matching event_vehicle_id against each
        carrier's tours -- a vehicle with no carrier match (e.g. a shared
        drt_freight_* vehicle) is not a real LMD tour and is omitted
        entirely; `excluded` vehicles are omitted too. runs reuse the same
        polyline_runs/simplify_latlon_m chain as drt.vehicles.
        A matched vehicle whose links all lack geometry keeps runs: [].
      - stops: order-based zip of a tour's service-start times to its
        service capacityDemands (same demand-lookup default of 1 as
        freight_events.parcels_per_hour_by_provider), each stop's coords
        are the midpoint of the vehicle's nearest PRECEDING entered-link at
        that start time; a start with no known preceding link is skipped.
      - heat: entered-link counts over ALL freight vehicles (no carrier
        match required, no exclusion filter), midpoint per link. One layer
        for the whole fleet: the LMD map's provider/carrier/vehicle
        selectors filter tours and stops, not the heatmap.
      - depots: shared verbatim with drt.depots (same source list). Written
        to map_data.json, but render_maps draws depots on the DRT map only;
        the LMD map has no depot layer.

All emitted coordinates are [lat, lon], rounded to 5 decimals.
"""
import json
from pathlib import Path

import pandas as pd
from pyproj import Transformer

import freight_classify
import geometry
import pax_only
import run_paths
from parse_checks import MissingColumnError, require_columns

TF = Transformer.from_crs("EPSG:25832", "EPSG:4326", always_xy=True)

DEFAULT_CAP = 8
HOYERSWERDA_CENTER = [51.44, 14.24]
# Douglas-Peucker tolerance of the map polylines, in metres (audit RND-02). Keeps
# the boards under the size budget, and a dead-end spur driven there and back
# stays visible (the old collinearity drop collapsed it to a dot).
MAP_TOLERANCE_M = 5.0


# --------------------------------------------------------------- vehicles

def _polyline_runs(subpath, link_geo):
    """[(link_id, _)] -> simplified [[lat,lon], ...] runs. Extracted so the
    occupancy and usage bucketings below cannot drift apart."""
    runs = []
    for run in geometry.polyline_runs(subpath, link_geo or {}):
        simplified = geometry.simplify_latlon_m(run, MAP_TOLERANCE_M)
        if simplified:
            runs.append([[round(lat, 5), round(lon, 5)] for lat, lon in simplified])
    return runs


def _usage_key(occ_pax, occ_parcels, in_freight_window):
    """The four map categories. Freight is recognised two ways because the two
    integrated arms model it differently: 1c carries parcels as `parcel_`
    persons, so `occ_parcels` counts them directly, while 1d moves freight in
    capsules and leaves occ_parcels at 0 -- there the MODULAR_FREIGHT_DRIVE
    task window is what marks a freight leg (geometry.py:72-74).

    "both" is therefore reachable on 1c only: a capsule swap is exclusive by
    construction, which is a property of the scenario, not of this code."""
    freight = occ_parcels > 0 or in_freight_window
    if occ_pax > 0:
        return "both" if freight else "pax"
    return "freight" if freight else "empty"


def _build_vehicles(veh_path, link_geo, veh_path_ts=None, freight_wins=None):
    """veh_path[v] = [(link_id, occ), ...] -> {v: {"segs": {"<occ>": [[[lat,lon],...] per run]},
    "usegs": {"pax"|"freight"|"both"|"empty": [...]}, "stops": []}}. `stops` is
    filled in later by _attach_stops(). A vehicle whose links are all absent
    from link_geo keeps segs={} (not dropped).

    `usegs` is built only when the DETAILED paths are supplied (4-tuples with
    the pax/parcel split and the event time, geometry.reconstruct_drt_paths_detailed);
    without them the map simply offers occupancy colouring alone, as before."""
    from extract_emissions import _in_windows   # single source of truth for the windows

    # Usage buckets duplicate every polyline, so they are only built when the run
    # actually carries freight on the DRT fleet. On a baseline/married run the
    # usage mode would say nothing the occupancy colouring does not already show,
    # and building it anyway grew the married250 page from 6.1 MB to 8.8 MB
    # (test_real_married250 budget). Data-driven, not a scenario check: 1c is
    # recognised by occ_parcels, 1d by its freight windows.
    has_freight = bool(freight_wins) or any(
        parcels > 0
        for path in (veh_path_ts or {}).values()
        for _lid, _pax, parcels, _t in path)

    vehicles = {}
    for veh, path in (veh_path or {}).items():
        by_occ = {}
        for link_id, occ in path:
            by_occ.setdefault(occ, []).append((link_id, occ))
        segs = {}
        for occ, subpath in by_occ.items():
            runs = _polyline_runs(subpath, link_geo)
            if runs:
                segs[str(occ)] = runs

        usegs = {}
        ts_path = (veh_path_ts or {}).get(veh) if has_freight else None
        if ts_path:
            wins = (freight_wins or {}).get(veh, ())
            by_use = {}
            for link_id, occ_pax, occ_parcels, t in ts_path:
                key = _usage_key(occ_pax, occ_parcels, _in_windows(t, wins))
                by_use.setdefault(key, []).append((link_id, 0))
            for key, subpath in by_use.items():
                runs = _polyline_runs(subpath, link_geo)
                if runs:
                    usegs[key] = runs

        vehicles[veh] = {"segs": segs, "usegs": usegs, "stops": []}
    return vehicles


# --------------------------------------------------------------- legs csv

def _time_col(df):
    for c in ("departureTime", "startTime"):
        if c in df.columns:
            return c
    return None


def _load_legs(run_dir, prefix, n_sample):
    """Returns a DataFrame with added pu_lat/pu_lon/do_lat/do_lon (WGS84,
    rounded 5) columns, or None if the legs CSV is absent. n_sample (if set
    and the row count exceeds it) downsamples the RAW rows first (the
    legacy lever), before the coordinate transform / pu/do construction."""
    path = Path(run_dir) / (prefix + ".output_drt_legs_drt.csv")
    if not path.exists():
        return None
    df = pd.read_csv(path, sep=";")
    # vehicleId and the time column used to be optional here: without them every vehicle
    # silently lost its stop badges (or got t=0). personId stays optional on purpose, see
    # pax_only.split_parcels.
    require_columns(df.columns, ("fromX", "fromY", "toX", "toY", "vehicleId"), path)
    if _time_col(df) is None:
        raise MissingColumnError("departureTime' or 'startTime", path)
    df = df.dropna(subset=["fromX", "fromY", "toX", "toY"])
    df = df.reset_index(drop=True)
    if n_sample is not None and len(df) > n_sample:
        df = df.sample(n_sample, random_state=42).reset_index(drop=True)
    if df.empty:
        df = df.assign(pu_lat=[], pu_lon=[], do_lat=[], do_lon=[])
        return df
    # NB: pass plain python lists (not numpy arrays) -- pyproj emits a
    # ndim>0-to-scalar DeprecationWarning when transforming length-1 numpy
    # arrays.
    pu_lon, pu_lat = TF.transform(list(df["fromX"]), list(df["fromY"]))
    do_lon, do_lat = TF.transform(list(df["toX"]), list(df["toY"]))
    df = df.assign(
        pu_lat=[round(v, 5) for v in pu_lat], pu_lon=[round(v, 5) for v in pu_lon],
        do_lat=[round(v, 5) for v in do_lat], do_lon=[round(v, 5) for v in do_lon],
    )
    return df


def _pu_do(legs):
    """Pickup/dropoff points for the "Heatmap Einstiege/Ausstiege" layers --
    passenger legs only. On a Shared-Use run the legs CSV also holds one leg
    per parcel segment (person id `parcel_*`), all of them picked up at a
    depot; drawn into a layer labelled boardings they put its hottest spots on
    the depots. Same filter as timeseries.py and distributions.py; a no-op on
    every other scenario. The per-vehicle stop badges (_attach_stops) keep the
    parcel legs, with the parcel id in the tooltip."""
    if legs is None or legs.empty:
        return [], []
    legs, _parcels = pax_only.split_parcels(legs, "personId")
    pu = [[la, lo] for la, lo in zip(legs["pu_lat"], legs["pu_lon"])]
    do = [[la, lo] for la, lo in zip(legs["do_lat"], legs["do_lon"])]
    return pu, do


def _attach_stops(vehicles, legs):
    """Fills each vehicle's "stops" list from the (possibly downsampled)
    legs, filtered by vehicleId, numbered 1..n by departure order. Each leg
    emits a pu record (from-coord) and a do record (to-coord) sharing `n`
    and `t` (departure/start time if a column for it exists, else 0)."""
    for veh, entry in vehicles.items():
        stops = []
        if legs is not None and not legs.empty and "vehicleId" in legs.columns:
            sub = legs[legs["vehicleId"] == veh]
            if not sub.empty:
                col = _time_col(sub)
                if col is not None:
                    sub = sub.sort_values(col)
                sub = sub.reset_index(drop=True)
                for n, row in enumerate(sub.itertuples(), start=1):
                    t = int(getattr(row, col)) if col is not None else 0
                    # personId feeds the badge hover (who boarded / alighted here)
                    person = str(getattr(row, "personId", ""))
                    stops.append({"lat": row.pu_lat, "lon": row.pu_lon, "t": t, "n": n,
                                  "kind": "pu", "person": person})
                    stops.append({"lat": row.do_lat, "lon": row.do_lon, "t": t, "n": n,
                                  "kind": "do", "person": person})
        entry["stops"] = stops


# --------------------------------------------------------------- cap

CAP_KPI = "drt_vehicle_capacity"


def _read_cap(run_dir, default=DEFAULT_CAP):
    """DRT seat count for the occupancy colouring, from the `drt_vehicle_capacity` KPI.

    The previous lookup matched any kpi_name containing "capacity" AND a kpi_group
    containing "drt" -- no such row is ever written to kpis_long.csv (the only
    "capacity" KPI lives in the separate kpis_provider.csv, under kpi_group "freight"),
    so the branch was unreachable and every map silently used DEFAULT_CAP. extract_drt
    now emits the seat count from the DVRP fleet file under the exact name matched here."""
    path = Path(run_dir) / "analysis" / "kpis_long.csv"
    if not path.exists():
        return default
    try:
        df = pd.read_csv(path, sep=";")
        require_columns(df.columns, ("kpi_name", "value"), path)
        rows = df[df["kpi_name"].astype(str) == CAP_KPI]
        if not rows.empty:
            return int(float(rows.iloc[0]["value"]))
        print("[maps] " + CAP_KPI + " KPI absent (no fleet file?) -- occupancy scaled to "
              + str(default) + " seats")  # ASCII only
    except MissingColumnError:
        raise                    # a broken input, not an absent optional KPI
    except Exception as e:
        print("[maps] cap KPI read skipped: " + str(e))  # ASCII only
    return default


#: Mirrors extract_drt.MODULAR_CONTAMINATION_KPI's VALUE ("modular_contaminated_kpis")
#: as its own local literal -- same precedent as CAP_KPI above: maps.py reads
#: kpis_long.csv directly by name rather than importing extract_drt.
MODULAR_MARKER_KPI = "modular_contaminated_kpis"


def _read_modular_marker(run_dir):
    """Whether this run's kpis_long.csv carries the meta/modular_contaminated_kpis
    provenance row (Task 3/4, METHODS-LOG 2.14: on a 1d MODULAR run freight
    excursions on the SAME vehicles appear as ordinary empty DRT drives on the
    map). Same read pattern as `_read_cap` -- independent of build_map_data's
    other args, since kpis_long.csv always lives at <run_dir>/analysis/. False
    (not a missing key) when the CSV/row is absent, so callers can test the
    flag directly without a `.get(...) is not None` dance."""
    path = Path(run_dir) / "analysis" / "kpis_long.csv"
    if not path.exists():
        return False
    try:
        df = pd.read_csv(path, sep=";")
        require_columns(df.columns, ("kpi_name",), path)
        return bool((df["kpi_name"].astype(str) == MODULAR_MARKER_KPI).any())
    except MissingColumnError:
        raise
    except Exception as e:
        print("[maps] modular marker read skipped: " + str(e))  # ASCII only
    return False


# --------------------------------------------------------------- optional layers

def _service_area(run_dir):
    """Returns (rings, service_poly) or None. Lazy geopandas import: on
    ImportError, missing shp, or any read error -> None + ASCII note (never
    raises). Port of build_drt_dashboard.py:247-259."""
    shp = run_paths.input_root(run_dir) / "lausitz" / "drt" / "drt-service-area.shp"
    try:
        import geopandas as gpd
    except ImportError:
        print("[maps] geopandas not installed -- service_area skipped")
        return None
    try:
        if not shp.exists():
            print("[maps] service-area shp not found -- service_area skipped")
            return None
        sa = gpd.read_file(shp)
        service_poly = sa.geometry.union_all() if hasattr(sa.geometry, "union_all") else sa.geometry.unary_union
        rings = []
        for g in sa.geometry.tolist():
            for p in (g.geoms if g.geom_type == "MultiPolygon" else [g]):
                xs, ys = p.exterior.xy
                lo, la = TF.transform(list(xs), list(ys))
                rings.append([[round(a, 5), round(o, 5)] for a, o in zip(la, lo)])
        return rings, service_poly
    except Exception as e:
        print("[maps] service-area read FAILED: " + str(e))  # ASCII only
        return None


def _depots(run_dir):
    """Returns a list of {"name","lat","lon"} or None. Port of
    build_drt_dashboard.py:291-299 -- with one intentional deviation: the
    legacy script uppercases the provider name (`p.upper()`) for its display
    label, but v2 keeps the provider name verbatim from the CSV (lowercase),
    consistent with how PROVIDER_SLOTS/CAT/classify key providers elsewhere
    in v2. Uppercasing here would be inconsistent with that convention and
    could break any future name-to-provider matching."""
    path = run_paths.input_root(run_dir) / "lausitz" / "hubs" / "lmd-depots.csv"
    try:
        if not path.exists():
            print("[maps] depots csv not found -- depots skipped")
            return None
        dep = pd.read_csv(path, sep=";")
        require_columns(dep.columns, ("provider", "x", "y"), path)
        lon, lat = TF.transform(list(dep["x"]), list(dep["y"]))
        return [{"name": p, "lat": round(la, 5), "lon": round(lo, 5)}
                for p, la, lo in zip(dep["provider"], lat, lon)]
    except MissingColumnError:
        raise                    # an absent FILE skips the layer; a broken one aborts
    except Exception as e:
        print("[maps] depots read FAILED: " + str(e))  # ASCII only
        return None


# --------------------------------------------------------------- lmd (Task 7)

def _link_midpoint(link_geo, link_id):
    """Rounded (lat, lon) midpoint of `link_id`'s geometry, or None if the
    link is absent from `link_geo`."""
    g = (link_geo or {}).get(link_id)
    if g is None:
        return None
    return round((g.flat + g.tlat) / 2, 5), round((g.flon + g.tlon) / 2, 5)


def _evid_lookup(carriers):
    """evid -> (provider, carrier_id) for every tour of every carrier, keyed
    by TourDef.event_vehicle_id(carrier_id) -- the same id fev.veh_links is
    keyed on for a real freight vehicle."""
    lookup = {}
    for c in carriers or []:
        prov = freight_classify.provider_of(c.carrier_id, c.attrs.get("provider"))
        for t in c.tours:
            lookup[t.event_vehicle_id(c.carrier_id)] = (prov, c.carrier_id)
    return lookup


def _lmd_tours(fev, carriers, excluded, link_geo):
    """One entry per freight vehicle that resolves to a (provider, carrier)
    via `_evid_lookup` -- an unmatched vehicle (e.g. a shared drt_freight_*
    id) is not a real LMD tour and is omitted. `excluded` vehicles are
    omitted too. runs reuse the same polyline_runs/
    simplify_latlon_m chain as the DRT vehicles layer; a matched vehicle whose
    links are all absent from link_geo keeps runs: []."""
    lookup = _evid_lookup(carriers)
    link_geo = link_geo or {}
    tours = []
    for veh, path in (fev.veh_links or {}).items():
        if veh in (excluded or set()):
            continue
        resolved = lookup.get(veh)
        if resolved is None:
            continue
        prov, carrier_id = resolved
        runs = []
        for run in geometry.polyline_runs(path, link_geo):
            simplified = geometry.simplify_latlon_m(run, MAP_TOLERANCE_M)
            if simplified:
                runs.append([[round(lat, 5), round(lon, 5)] for lat, lon in simplified])
        tours.append({"veh": veh, "provider": prov, "carrier": carrier_id, "runs": runs})
    return tours


def _nearest_preceding_link(veh_links, t):
    """Link id of the entry in `veh_links` ([(link_id, link_time), ...])
    with the largest link_time <= t, or None if no such entry exists."""
    best_link, best_time = None, None
    for link_id, link_time in veh_links or []:
        if link_time <= t and (best_time is None or link_time > best_time):
            best_link, best_time = link_id, link_time
    return best_link


def _lmd_stops(fev, carriers, excluded, link_geo):
    """Per-stop records: for each carrier tour (skipping `excluded`
    vehicles), zip the vehicle's service-start times to its services'
    capacityDemands by order (same demand.get(sid, 1) default as
    freight_events.parcels_per_hour_by_provider). Each stop sits at the
    midpoint of the vehicle's nearest preceding entered-link at that start
    time; a start with no known preceding link (or a link absent from
    link_geo) is skipped."""
    excluded = excluded or set()
    stops = []
    for c in carriers or []:
        prov = freight_classify.provider_of(c.carrier_id, c.attrs.get("provider"))
        demand = {sid: s.capacity_demand for sid, s in c.services.items()}
        for t in c.tours:
            vid = t.event_vehicle_id(c.carrier_id)
            if vid in excluded:
                continue
            starts = fev.service_starts.get(vid, [])
            demands = [demand.get(sid, 1) for sid in t.service_ids]
            veh_links = fev.veh_links.get(vid, [])
            for st, d in zip(starts, demands):
                link_id = _nearest_preceding_link(veh_links, st)
                if link_id is None:
                    continue
                mid = _link_midpoint(link_geo, link_id)
                if mid is None:
                    continue
                lat, lon = mid
                # `carrier` feeds the map's carrier filter; without it that filter skipped
                # every stop (render_maps pass(): objects without a carrier always pass).
                stops.append({"lat": lat, "lon": lon, "provider": prov, "carrier": c.carrier_id,
                              "veh": vid, "t": int(st), "demand": d})
    return stops


def _lmd_heat(fev, link_geo):
    """Entered-link counts over ALL freight vehicles in fev.veh_links (no
    carrier match required, no exclusion filter -- raw link usage). Links
    absent from link_geo are skipped."""
    counts = {}
    for entries in (fev.veh_links or {}).values():
        for link_id, _time in entries:
            counts[link_id] = counts.get(link_id, 0) + 1
    heat = []
    for link_id, cnt in counts.items():
        mid = _link_midpoint(link_geo, link_id)
        if mid is None:
            continue
        lat, lon = mid
        heat.append([lat, lon, cnt])
    return heat


def _build_lmd(fev, carriers, excluded, link_geo, depots):
    return {
        "tours": _lmd_tours(fev, carriers, excluded, link_geo),
        "stops": _lmd_stops(fev, carriers, excluded, link_geo),
        "heat": _lmd_heat(fev, link_geo),
        "depots": depots or [],
    }


# --------------------------------------------------------------- center

def _compute_center(pu, do, link_geo, depots):
    pts = list(pu) + list(do)
    if not pts and link_geo:
        pts = [[g.flat, g.flon] for g in link_geo.values()] + [[g.tlat, g.tlon] for g in link_geo.values()]
    if not pts and depots:
        pts = [[d["lat"], d["lon"]] for d in depots]
    if not pts:
        return list(HOYERSWERDA_CENTER)
    lat = sum(p[0] for p in pts) / len(pts)
    lon = sum(p[1] for p in pts) / len(pts)
    return [round(lat, 5), round(lon, 5)]


# --------------------------------------------------------------- capsule tours (1d)

#: The three sections of a capsule tour (modular_tours), in driving order.
TOUR_SECTIONS = ("approach", "delivery", "return")


def build_modular(tours, veh_path_ts, link_geo):
    """{"tours": [...]} for the map of the capsule tours, {} without tours. Per tour:

        id, district, veh, t0 (dispatched), t1 (completed, None if it never came back), parcels
        segs    {"approach"|"delivery"|"return": [[[lat, lon], ...] per run]} -- the links the
                vehicle entered between dispatch and completion, cut where the capsule came
                aboard and where the last stop was served (the sections of modular_tours)
        stops   [{"n", "lat", "lon", "t", "p"}] in serving order, on the midpoint of the stop's
                link; `t` = start of the stop, `p` = parcels
        stops_missing   served stops that cannot be drawn (no link recorded, or the link is
                not in `link_geo`)

    `tours` = modular_tours.read_tours, `veh_path_ts` = geometry.reconstruct_drt_paths_detailed.
    A tour without stops has no delivery section: its capsule time counts as return, as in
    modular_tours.sections."""
    out = []
    for tour in tours or []:
        t0, t1 = tour["dispatched_s"], tour["completed_s"]
        end = t1 if t1 is not None else float("inf")
        on = tour["capsule_on_s"] if tour["capsule_on_s"] is not None else end
        last = tour["last_stop_s"] if tour["last_stop_s"] is not None else on
        by_section = {s: [] for s in TOUR_SECTIONS}
        for link_id, _pax, _parcels, t in (veh_path_ts or {}).get(tour["vehicle"]) or []:
            if t < t0 or t > end:
                continue
            key = "approach" if t < on else ("delivery" if t <= last else "return")
            by_section[key].append((link_id, 0))
        segs = {}
        for key in TOUR_SECTIONS:
            runs = _polyline_runs(by_section[key], link_geo)
            if runs:
                segs[key] = runs
        stops, missing = [], 0
        for n, point in enumerate(tour.get("stop_points") or [], 1):
            mid = _link_midpoint(link_geo, point["link"]) if point["link"] else None
            if mid is None:
                missing += 1
                continue
            start = point["start_s"] if point["start_s"] is not None else point["served_s"]
            stops.append({"n": n, "lat": mid[0], "lon": mid[1], "t": start, "p": point["parcels"]})
        out.append({"id": tour["tour"], "district": tour["district"], "veh": tour["vehicle"],
                    "t0": t0, "t1": t1, "parcels": tour["parcels_planned"], "segs": segs,
                    "stops": stops, "stops_missing": missing})
    return {"tours": out} if out else {}


# --------------------------------------------------------------- public API

def build_map_data(run_dir, prefix, veh_path=None, link_geo=None, fev=None,
                    carriers=None, excluded=None, n_sample=None,
                    veh_path_ts=None, freight_wins=None, capsule_tours=None):
    """Assembles the map_data dict consumed verbatim by render_maps.py
    (Task 8). `lmd` stays `{}` unless `fev` (a freight_events.FreightEvents)
    is supplied, in which case it is built from `fev`/`carriers`/`excluded`/
    `link_geo` (Task 7) -- see the module docstring for the construction."""
    run_dir = Path(run_dir)
    veh_path = veh_path or {}
    link_geo = link_geo or {}
    excluded = excluded or set()

    vehicles = _build_vehicles(veh_path, link_geo, veh_path_ts, freight_wins)
    legs = _load_legs(run_dir, prefix, n_sample)
    pu, do = _pu_do(legs)
    _attach_stops(vehicles, legs)

    drt = {
        "vehicles": vehicles,
        "pu": pu,
        "do": do,
        "cap": _read_cap(run_dir),
        "modular_contaminated": _read_modular_marker(run_dir),
    }

    sa = _service_area(run_dir)
    if sa is not None:
        drt["service_area"] = sa[0]  # sa = (rings, polygon); polygon no longer consumed

    depots = _depots(run_dir)
    if depots is not None:
        drt["depots"] = depots

    center = _compute_center(pu, do, link_geo, depots)

    lmd = {}
    if fev is not None:
        lmd = _build_lmd(fev, carriers, excluded, link_geo, depots)

    md = {"center": center, "drt": drt, "lmd": lmd}
    # 1d: the capsule tours one by one (render_maps draws them on the Kapsel-Tausch tab)
    modular = build_modular(capsule_tours, veh_path_ts, link_geo)
    if modular:
        md["modular"] = modular
    return md


def write(map_data, out_file):
    with open(out_file, "w", encoding="utf-8") as f:
        json.dump(map_data, f, separators=(",", ":"))
