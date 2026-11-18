# -*- coding: utf-8 -*-
"""Bedienspitze (service peak) and the 5-min service profile (spec 4.9, Task A16).

v1 reported MATSim's `minCountIdleVehicles` as a stand-in for the peak. v2 reports
the service peak instead: vehicles carrying a passenger or on their way to one,
without rebalancing and without the homing drive. MATSim's own counters cannot
give it -- in 1c parcel persons ride as DVRP passengers, in 1d the capsule swap
carries the native STOP task type -- so it is built here from the reconstructed
task sequence (`drt_service_time.reconstruct`, `per_veh[v]["task_seq"]`) and the
person ids of `PersonEntersVehicle`/`PersonLeavesVehicle` in the DRT cache.

Categories (exclusive, first match wins, evaluated per vehicle at every instant)
------------------------------------------------------------------------------
1. ``passenger``   a passenger (person id without `pax_only.PARCEL_PREFIX`, not the
                   driver) is aboard, OR the vehicle is in a passenger task: a STOP
                   in which a passenger boards or alights, or the APPROACH to a
                   passenger pickup. Approach = the run of DRIVE tasks immediately
                   preceding a STOP in which a passenger boards (walking back over
                   consecutive DRIVE tasks only; any other task -- STAY, STOP,
                   RELOCATE, freight -- ends the run). Parcels loaded or delivered
                   at the same time do not change this.
2. ``freight``     parcel aboard, the same STOP/approach rule for parcel persons
                   (1c), or a Modular freight task (`FREIGHT_DRIVE`, `FREIGHT_STOP`,
                   the capsule swap `RETOOLING`; 1d).
3. ``rebalancing`` `REBALANCE` task (RELOCATE before the homing start).
4. ``homing``      `HOMING` task (RELOCATE at/after the homing start).
5. ``idle``        inactive (STAY, or no task) inside the vehicle's service window.
6. ``off_duty``    inactive outside it.

Activity is classified by rank FIRST, inside or outside the service window: a ride
or homing drive that runs past the window end stays `passenger`/`homing`; that time
is reported as `vehicle_hours_overtime`. Only inactive time is split by the window.

A DRIVE/STOP task that none of the rules reach (a drive followed by a STAY, a stop
nobody boards or leaves at) is NOT passenger (ruling A16 fix round 1: spec 4.9 allows
passenger only for "Fahrgast an Bord oder Anfahrt zu einem Fahrgast", and booking it
there could only bias the peak upward). It is booked like inactive time by the
vehicle's window -- idle inside, off_duty outside -- so the six categories still
close, and reported as `unattributed_service_s` / `unattributed_service_tasks` (meta
rows) so it stays visible. On the v1 runs it is 0 h. A task type the
reconstruction does not know (anything outside `drt_service_time.COMPOSITION_KEYS`)
is counted as inactive and reported as `unknown_task_s`.

``mixed_diag`` = passenger AND parcel aboard at the same time. A diagnosis only: it
is NOT a seventh category and not added to the six.

Each slot value is the mean number of vehicles in that category over the slot
(vehicle-seconds / slot length). Horizon = `recon["sim_horizon"]` (= the sim end,
or the last DRT event if that is later; tasks still open at the sim end are already
closed there by the reconstruction). The last slot is shorter when the horizon is not
a multiple of the step; `slot_end_s` carries its true end. Invariant, asserted on
every call: sum of the six categories x slot length = n_vehicles x horizon.

Performance: per vehicle, every task/boarding/window boundary is a breakpoint; each
elementary segment is classified once (numpy) and integrated onto the slot grid via
its cumulative sum -- no per-second loop.
"""
import re
from pathlib import Path

import numpy as np
import pandas as pd

from common import row
from pax_only import PARCEL_PREFIX

CATEGORIES = ("passenger", "freight", "rebalancing", "homing", "idle", "off_duty")
ACTIVE = ("passenger", "freight", "rebalancing", "homing")
COLUMNS = ("slot_start_s", "slot_end_s") + CATEGORIES + ("mixed_diag",)
PROFILE_FILE = "service_profile_5min.csv"
STEP_S = 300

#: task_seq bucket names (drt_service_time._classify / COMPOSITION_KEYS).
SERVICE_BUCKETS = ("DRIVE", "STOP")
FREIGHT_BUCKETS = ("FREIGHT_DRIVE", "FREIGHT_STOP", "RETOOLING")
KNOWN_BUCKETS = SERVICE_BUCKETS + FREIGHT_BUCKETS + ("REBALANCE", "HOMING", "STAY")

_RE_TIME = re.compile(r'\btime="([^"]+)"')
_RE_PERS = re.compile(r'\bperson="([^"]+)"')
_RE_VEH = re.compile(r'\bvehicle="([^"]+)"')
_ENTER, _LEAVE = 'type="PersonEntersVehicle"', 'type="PersonLeavesVehicle"'


def read_boardings(drt_cache):
    """vehicle -> list of (time, delta, is_parcel) from the DRT cache; the driver
    (person == vehicle) is excluded, like in drt_service_time."""
    out = {}
    with open(drt_cache, "r", encoding="utf-8") as f:
        for line in f:
            if _ENTER in line:
                d = 1
            elif _LEAVE in line:
                d = -1
            else:
                continue
            mt, mp, mv = _RE_TIME.search(line), _RE_PERS.search(line), _RE_VEH.search(line)
            if not (mt and mp and mv):
                continue
            v, p = mv.group(1), mp.group(1)
            if p == v or not v.startswith("drt_"):
                continue
            out.setdefault(v, []).append((float(mt.group(1)), d, p.startswith(PARCEL_PREFIX)))
    return out


def _step_count(changes, mids):
    """Occupancy (count) at each mid point from (time, delta) changes."""
    if not changes:
        return np.zeros(len(mids))
    changes = sorted(changes)
    ct = np.array([c[0] for c in changes])
    cum = np.cumsum([c[1] for c in changes])
    j = np.searchsorted(ct, mids, side="right")
    return np.where(j > 0, cum[np.maximum(j - 1, 0)], 0)


def _task_flags(seq, events):
    """(pax_task, parcel_task) boolean arrays over `seq`: STOPs with a boarding or
    alighting of that kind, plus the DRIVE run immediately preceding a STOP with a
    pickup of that kind (the approach).

    Boundary rule, from MATSim's event order (checked on b120rgs/d1c/d1d): a
    passenger BOARDS at the END of the stop (PersonEntersVehicle at the stop's
    task-end time, emitted just before its dvrpTaskEnded) and ALIGHTS at its START
    (PersonLeavesVehicle right after dvrpTaskStarted). So at a time t shared by two
    back-to-back STOPs, a boarding belongs to the stop ENDING at t and an
    alighting to the stop STARTING at t. (The three v1 runs hold no back-to-back
    STOPs at all; the rule matters for robustness only.)"""
    n = len(seq)
    pax, parcel = np.zeros(n, bool), np.zeros(n, bool)
    stop_idx = [i for i, r in enumerate(seq) if r[2] == "STOP"]
    if not stop_idx or not events:
        return pax, parcel
    s0 = np.array([seq[i][0] for i in stop_idx])
    s1 = np.array([seq[i][1] for i in stop_idx])
    pickup_pax, pickup_parcel = set(), set()
    for t, d, is_parcel in events:
        if d > 0:   # boarding: the first stop that ends at or after t
            k = int(np.searchsorted(s1, t, side="left"))
            if k >= len(s1) or t < s0[k]:
                continue
        else:       # alighting: the last stop that starts at or before t
            k = int(np.searchsorted(s0, t, side="right")) - 1
            if k < 0 or t > s1[k]:
                continue
        i = stop_idx[k]
        (parcel if is_parcel else pax)[i] = True
        if d > 0:
            (pickup_parcel if is_parcel else pickup_pax).add(i)
    for pickups, flags in ((pickup_pax, pax), (pickup_parcel, parcel)):
        for i in pickups:
            j = i - 1
            while j >= 0 and seq[j][2] == "DRIVE":
                flags[j] = True
                j -= 1
    return pax, parcel


def _vehicle(seq, events, window, horizon):
    """Elementary segments of one vehicle: (bounds, {category: bool mask}, extras)."""
    seq = sorted(seq, key=lambda r: r[0])
    w0, w1 = window
    pts = [0.0, horizon, w0, w1]
    for t0, t1, _ in seq:
        pts += [t0, t1]
    pts += [e[0] for e in events]
    b = np.unique(np.clip(np.array(pts, float), 0.0, horizon))
    mids = (b[:-1] + b[1:]) / 2.0

    pax_on = _step_count([(t, d) for t, d, p in events if not p], mids) > 0
    parcel_on = _step_count([(t, d) for t, d, p in events if p], mids) > 0

    pax_task, parcel_task = _task_flags(seq, events)
    if seq:
        t0s = np.array([r[0] for r in seq]); t1s = np.array([r[1] for r in seq])
        buckets = np.array([r[2] for r in seq], dtype=object)
        i = np.searchsorted(t0s, mids, side="right") - 1
        ic = np.maximum(i, 0)
        valid = (i >= 0) & (mids < t1s[ic])
        bucket = np.where(valid, buckets[ic], "")
        in_pax_task = valid & pax_task[ic]
        in_parcel_task = valid & parcel_task[ic]
    else:
        bucket = np.full(len(mids), "", dtype=object)
        in_pax_task = in_parcel_task = np.zeros(len(mids), bool)
        ic = np.zeros(len(mids), int)

    is_service = np.isin(bucket, SERVICE_BUCKETS)
    passenger = pax_on | in_pax_task
    rest = ~passenger
    freight = rest & (parcel_on | in_parcel_task | np.isin(bucket, FREIGHT_BUCKETS))
    rest &= ~freight
    rebalancing = rest & (bucket == "REBALANCE")
    rest &= ~rebalancing
    homing = rest & (bucket == "HOMING")
    rest &= ~homing
    # Not passenger (module docstring): stays in `rest`, i.e. idle/off_duty by window.
    unattributed = rest & is_service
    unknown = rest & (bucket != "") & ~np.isin(bucket, KNOWN_BUCKETS)
    in_window = (mids >= w0) & (mids < w1)
    idle = rest & in_window
    off_duty = rest & ~in_window
    masks = {"passenger": passenger, "freight": freight, "rebalancing": rebalancing,
             "homing": homing, "idle": idle, "off_duty": off_duty,
             "mixed_diag": pax_on & parcel_on}
    dur = np.diff(b)
    active = passenger | freight | rebalancing | homing
    extras = {"overtime_s": float(dur[active & ~in_window].sum()),
              "unattributed_service_s": float(dur[unattributed].sum()),
              "unattributed_service_tasks": int(len(np.unique(ic[unattributed]))),
              "unknown_task_s": float(dur[unknown].sum())}
    return b, masks, extras


def _integrate(b, mask, edges):
    """Vehicle-seconds of `mask` inside each [edges[k], edges[k+1])."""
    dur = np.diff(b) * mask
    cum = np.concatenate(([0.0], np.cumsum(dur)))
    k = np.clip(np.searchsorted(b, edges, side="right") - 1, 0, len(dur) - 1)
    f = cum[k] + (edges - b[k]) * mask[k]
    f[-1] = cum[-1]
    return np.diff(f)


def profile_and_totals(recon, drt_cache, step_s=STEP_S):
    """(profile DataFrame, totals dict). See the module docstring for the rules.

    totals: n_vehicles, horizon_s, vehicle_seconds {category + mixed_diag},
    per_vehicle {veh: {category + mixed_diag: s}}, overtime_s,
    unattributed_service_s, unattributed_service_tasks, unknown_task_s,
    windows_known."""
    horizon = float(recon.get("sim_horizon") or recon["fleet"].get("sim_end_s") or 0.0)
    windows = recon["fleet"].get("windows") or {}
    vehicles = list(recon["per_veh"])
    boardings = read_boardings(drt_cache)
    keys = CATEGORIES + ("mixed_diag",)
    edges = np.append(np.arange(0.0, horizon, float(step_s)), horizon) if horizon > 0 \
        else np.array([0.0])
    acc = {c: np.zeros(len(edges) - 1) for c in keys}
    totals = {"n_vehicles": len(vehicles), "horizon_s": horizon,
              "vehicle_seconds": {c: 0.0 for c in keys}, "per_vehicle": {},
              "overtime_s": 0.0, "unattributed_service_s": 0.0,
              "unattributed_service_tasks": 0, "unknown_task_s": 0.0,
              "windows_known": bool(windows)}
    if horizon > 0:
        for v in vehicles:
            # A vehicle missing from the fleet file is on duty for the whole horizon
            # (the same substitute drt_service_time uses for its shift span).
            win = windows.get(v, (0.0, horizon))
            b, masks, extras = _vehicle(recon["per_veh"][v].get("task_seq", []),
                                        boardings.get(v, []), win, horizon)
            pv = {}
            for c in keys:
                acc[c] += _integrate(b, masks[c], edges)
                pv[c] = float((np.diff(b) * masks[c]).sum())
                totals["vehicle_seconds"][c] += pv[c]
            totals["per_vehicle"][v] = pv
            for k, x in extras.items():
                totals[k] += x
    slot_len = np.diff(edges)
    df = pd.DataFrame({"slot_start_s": edges[:-1], "slot_end_s": edges[1:]})
    for c in keys:
        df[c] = acc[c] / slot_len if len(slot_len) else acc[c]
    total = sum(float((df[c] * slot_len).sum()) for c in CATEGORIES)
    expect = len(vehicles) * horizon
    if abs(total - expect) > 1e-6 * max(1.0, expect):
        raise AssertionError("service profile invariant broken: %r != %r" % (total, expect))
    totals["invariant_residual_s"] = total - expect
    return df[list(COLUMNS)], totals


def service_profile(recon, drt_cache, step_s=STEP_S):
    """The 5-min service profile (columns `COLUMNS`), vehicles per category,
    mean over each slot."""
    return profile_and_totals(recon, drt_cache, step_s)[0]


def kpi_rows(df, totals):
    """Peak and vehicle-hour KPI rows (group `system`)."""
    src = "events: task_seq + passenger ids, %d-s slots" % int(
        (df["slot_end_s"] - df["slot_start_s"]).max()) if len(df) else "events"
    vs = totals["vehicle_seconds"]
    out = []
    if len(df):
        k = int(df["passenger"].values.argmax())
        out.append(row("system", "service_peak_vehicles", float(df["passenger"].iloc[k]),
                       "vehicles", src))
        out.append(row("system", "service_peak_time_s", float(df["slot_start_s"].iloc[k]),
                       "s", src + " (slot start)"))
    for c in ACTIVE + ("idle", "off_duty"):
        out.append(row("system", "vehicle_hours_" + c, vs[c] / 3600.0, "h", src))
    out.append(row("system", "vehicle_hours_overtime", totals["overtime_s"] / 3600.0, "h",
                   src + "; active outside the vehicle's service window"))
    out.append(row("system", "vehicle_hours_mixed_diag", vs["mixed_diag"] / 3600.0, "h",
                   src + "; passenger and parcel aboard, diagnosis, not additive"))
    if totals["unattributed_service_s"] > 0:
        note = ("DRIVE/STOP time without passenger/parcel attribution, in %d task(s); "
                "NOT passenger, booked as idle/off_duty by the service window"
                % totals["unattributed_service_tasks"])
        out.append(row("meta", "service_profile_unattributed_hours",
                       totals["unattributed_service_s"] / 3600.0, "h", note))
        out.append(row("meta", "service_profile_unattributed_tasks",
                       totals["unattributed_service_tasks"], "tasks", note))
    if totals["unknown_task_s"] > 0:
        out.append(row("meta", "service_profile_unknown_task_hours",
                       totals["unknown_task_s"] / 3600.0, "h",
                       "task types unknown to the reconstruction, counted as inactive"))
    if not totals["windows_known"]:
        out.append(row("meta", "service_profile_no_windows", 1, "flag",
                       "no fleet file: every vehicle on duty for the whole horizon, "
                       "off_duty is 0 by construction"))
    return out


def write_profile(df, out_dir):
    path = Path(out_dir) / PROFILE_FILE
    df.to_csv(path, sep=";", index=False)
    return path
